package com.openjiuwen.distribution.search.index;

import com.fasterxml.jackson.databind.*;
import com.openjiuwen.distribution.search.client.*;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.storage.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.Consumer;

/** 派生索引的不可变对象快照，按类型分组保存文本和向量；完整校验后原子加载本节点BM25。 */
@Slf4j
@Component
@ConditionalOnProperty(name = {"skillhub.search.enabled", "skillhub.storage.enabled"}, havingValue = "true")
public class IndexSnapshotStore {
    private static final long MAX_BYTES = 512L * 1024 * 1024;
    private static final int MAX_LINE = 262144;
    private final StorageService storage;
    private final SearchProperties properties;
    private final ObjectMapper mapper;
    private final Bm25IndexClient bm25;
    private volatile String loaded;
    /** 独立快照解析器限制深度和字符串，不修改公共Jackson配置。 */
    public IndexSnapshotStore(StorageService storage, SearchProperties properties, ObjectMapper mapper, Bm25IndexClient bm25) {
        this.storage = storage; this.properties = properties; this.bm25 = bm25; this.mapper = mapper.copy();
        this.mapper.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.mapper.getFactory().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.mapper.getFactory().setStreamReadConstraints(com.fasterxml.jackson.core.StreamReadConstraints.builder()
                .maxNestingDepth(20).maxStringLength(32768).build());
    }
    /** 随机分配不可恢复的构建写入范围及本地临时文件，不接受外部指定旧构建ID。 */
    public Session begin() { return new Session(); }
    /** 当前节点是否已加载这个完整catalog。 */
    public boolean isLoaded(String key) { return Objects.equals(key, loaded) && bm25.isReady(); }
    /** 仅供持有构建锁且已安装对应本地完整视图的编排器标记，避免重复加载自己发布的快照。 */
    synchronized void markLoaded(String key) { loaded = key; }
    /** 修改工作视图前清除旧标记，发布失败时下一轮必须能重新装载已发布快照。 */
    synchronized void invalidateLoaded() { loaded = null; }

    /** 冷启动、广播和轮询均复用此入口；失败不替换旧BM25，也不标记新版本已经加载。 */
    public synchronized void reload(String catalogKey) {
        if (isLoaded(catalogKey)) return;
        if (catalogKey == null || !catalogKey.matches("index/catalog/[a-f0-9]{32}/manifest\\.json")) throw invalid();
        Catalog catalog;
        try (var input = storage.open(catalogKey, null)) {
            byte[] bytes = input.readNBytes(65537); if (bytes.length > 65536) throw invalid();
            catalog = mapper.readValue(bytes, Catalog.class);
        } catch (IOException ex) { throw unavailable(); }
        if (catalog == null || catalog.schema() != 1 || catalog.buildId() == null || !catalog.buildId().matches("[a-f0-9]{32}")
                || !catalogKey.equals(StorageKeyBuilder.indexManifestKey("catalog", catalog.buildId()))
                || !properties.getEmbeddingModel().equals(catalog.modelVersion()) || catalog.dimensions() != properties.getDimensions()
                || catalog.parts() == null || catalog.parts().size() != AssetType.values().length) throw invalid();
        Set<String> groups = new HashSet<>();
        for (var part : catalog.parts()) {
            if (part == null || Arrays.stream(AssetType.values()).noneMatch(type -> group(type).equals(part.group()))
                    || !groups.add(part.group()) || !dataKey(part.group(), catalog.buildId()).equals(part.key())
                    || part.size() < 0 || part.size() > MAX_BYTES || part.count() < 0 || part.sha256() == null || !part.sha256().matches("[a-f0-9]{64}")) throw invalid();
        }
        // 先校验每个文件完整性；任何分片损坏时不调用replaceAll。
        List<Path> files = new ArrayList<>();
        try {
            for (var part : catalog.parts()) files.add(download(part));
            bm25.replaceAll(accept -> {
                for (int i = 0; i < files.size(); i++) read(files.get(i), catalog.parts().get(i), record -> accept.accept(record.document()));
            });
            loaded = catalogKey;
        } finally { files.forEach(this::delete); }
    }

    /** 流式下载且同时计数/验摘要，声明大小不能放宽512MiB上限。 */
    private Path download(Part part) {
        Path path = null; boolean success = false;
        try {
            path = Files.createTempFile("skillhub-index-load-", ".ndjson"); var digest = digest(); long size = 0;
            try (var input = storage.open(part.key(), null); var output = Files.newOutputStream(path)) {
                byte[] buffer = new byte[8192]; int n;
                while ((n = input.read(buffer)) != -1) {
                    size += n; if (size > MAX_BYTES || size > part.size()) throw invalid();
                    digest.update(buffer, 0, n); output.write(buffer, 0, n);
                }
            }
            if (size != part.size() || !HexFormat.of().formatHex(digest.digest()).equals(part.sha256())) throw invalid();
            success = true; return path;
        } catch (IOException ex) { throw unavailable(); }
        finally { if (!success && path != null) delete(path); }
    }

    /** 按有界行解析，限制单条内存；文档类型、模型、向量维度及数量必须与清单一致。 */
    private void read(Path file, Part part, Consumer<VectorRecord> consumer) {
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            long count = 0; String line;
            while ((line = line(reader)) != null) {
                var record = mapper.readValue(line, VectorRecord.class); var doc = record.document();
                if (!part.group().equals(group(doc.assetType())) || !properties.getEmbeddingModel().equals(doc.modelVersion())
                        || record.embedding().size() != properties.getDimensions()) throw invalid();
                VectorNormalizer.normalize(record.embedding(), properties.getDimensions());
                consumer.accept(record); if (++count > part.count()) throw invalid();
            }
            if (count != part.count()) throw invalid();
        } catch (IOException | IllegalArgumentException ex) { throw invalid(); }
    }
    /** 防止BufferedReader.readLine在畸形快照上先分配超大字符串。 */
    private String line(Reader reader) throws IOException {
        var value = new StringBuilder(); int c;
        while ((c = reader.read()) != -1 && c != '\n') { if (value.length() >= MAX_LINE) throw invalid(); value.append((char) c); }
        return c == -1 && value.isEmpty() ? null : value.toString();
    }
    /** 分组沿用设计中的plugin路径，其余使用资产类型编码。 */
    static String group(AssetType type) { return type == AssetType.AGENT_PLUGIN ? "plugin" : type.getCode(); }
    /** 数据文件与manifest位于同一个不可变构建目录。 */
    private String dataKey(String group, String buildId) { return StorageKeyBuilder.indexManifestKey(group, buildId).replace("manifest.json", "records.ndjson"); }
    /** SHA-256固定算法。 */
    private MessageDigest digest() { try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); } }
    /** 只删除自己创建的临时文件，不递归扫描外部目录。 */
    private void delete(Path path) { try { Files.deleteIfExists(path); } catch (IOException ex) { log.warn("index snapshot temporary cleanup deferred"); } }
    /** 不泄露对象路径或模型响应。 */
    private BizException invalid() { return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "索引快照损坏或模型配置不匹配"); }
    /** 存储或临时文件错误统一503。 */
    private BizException unavailable() { return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "索引快照读写不可用"); }

    /** 完整catalog是唯一发布点，分组文件全部上传成功前不切换Redis指针。 */
    public record Catalog(int schema, String buildId, String modelVersion, int dimensions, List<Part> parts) { }
    /** 每种资产一份有完整性校验的文本/向量快照。 */
    public record Part(String group, String key, long size, String sha256, long count) { }

    /** 单次构建文件会话，关闭只清理本次拥有的本地文件；失败远端对象留作不可引用快照。 */
    public final class Session implements AutoCloseable {
        /** 复用公共一次许可，独占随机目录；普通PUT只用于这次新分配的目标。 */
        private final StorageWriteScope writeScope = StorageWriteScope.allocate();
        private final String buildId = writeScope.indexBuildId();
        private final Map<AssetType, Path> files = new EnumMap<>(AssetType.class);
        private final Map<AssetType, BufferedWriter> writers = new EnumMap<>(AssetType.class);
        private final Map<AssetType, Long> counts = new EnumMap<>(AssetType.class);
        private final Map<AssetType, Long> sizes = new EnumMap<>(AssetType.class);
        private boolean sealed;
        /** 创建六类文件，空分组也参与快照以保证冷节点得到完整视图。 */
        private Session() {
            try {
                for (var type : AssetType.values()) {
                    var file = Files.createTempFile("skillhub-index-build-", ".ndjson"); files.put(type, file);
                    writers.put(type, Files.newBufferedWriter(file, StandardCharsets.UTF_8)); counts.put(type, 0L); sizes.put(type, 0L);
                }
            } catch (IOException ex) { close(); throw unavailable(); }
        }
        /** 返回服务端分配的构建ID，仅供回执和日志使用，不代表可以重新获得写入许可。 */
        public String buildId() { return buildId; }
        /** 只写公共客户端产生的有界记录；不将全部资产或向量驻留内存。 */
        public void append(List<VectorRecord> records) {
            if (sealed) throw new IllegalStateException("快照已封存");
            try {
                for (var record : records) {
                    var type = record.document().assetType(); var writer = writers.get(type); String json = mapper.writeValueAsString(record);
                    long size = sizes.merge(type, (long) json.getBytes(StandardCharsets.UTF_8).length + 1, Long::sum);
                    if (json.length() > MAX_LINE || size > MAX_BYTES) throw invalid(); writer.write(json); writer.write('\n');
                    counts.merge(type, 1L, Long::sum);
                }
            } catch (IOException ex) { throw unavailable(); }
        }
        /** 全量构建完成后直接原子装载本次源，失败保留旧BM25视图。 */
        public void installLocal() {
            seal(); bm25.replaceAll(accept -> files.forEach((type, path) -> read(path,
                    new Part(group(type), dataKey(group(type), buildId), 0, "", counts.get(type)), r -> accept.accept(r.document()))));
        }
        /** 先上传六组数据和组清单，再上传catalog；调用方最后发布Redis指针。 */
        public String upload(IndexBuildLock.Lease lease) {
            seal(); List<Part> parts = new ArrayList<>();
            try {
                for (var entry : files.entrySet()) {
                    lease.check(); var path = entry.getValue(); long size = Files.size(path); if (size > MAX_BYTES) throw invalid();
                    var digest = digest(); try (var input = Files.newInputStream(path)) { byte[] buffer = new byte[8192]; int n;
                        while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n); }
                    String hash = HexFormat.of().formatHex(digest.digest()); String group = group(entry.getKey());
                    var part = new Part(group, dataKey(group, buildId), size, hash, counts.get(entry.getKey()));
                    try (var input = Files.newInputStream(path)) {
                        storage.uploadFresh(writeScope.indexRecords(group), input, size, "application/x-ndjson", Map.of("sha256", hash, "size", Long.toString(size)));
                    }
                    putJson(writeScope.indexManifest(group), part); parts.add(part);
                }
                lease.check(); String key = StorageKeyBuilder.indexManifestKey("catalog", buildId);
                putJson(writeScope.indexManifest("catalog"), new Catalog(1, buildId, properties.getEmbeddingModel(), properties.getDimensions(), List.copyOf(parts))); return key;
            } catch (IOException ex) { throw unavailable(); }
        }
        /** 关闭所有writer后才校验/上传，不允许读取未刷新正文。 */
        private void seal() {
            if (sealed) return;
            try { for (var writer : writers.values()) writer.close(); sealed = true; }
            catch (IOException ex) { throw unavailable(); }
        }
        /** 清单消费本次范围的一次许可，上传精确size和摘要，固定旧路径的条件写保护保持不变。 */
        private void putJson(StorageWriteScope.Target target, Object value) throws IOException {
            byte[] bytes = mapper.writeValueAsBytes(value); String hash = HexFormat.of().formatHex(digest().digest(bytes));
            storage.uploadFresh(target, new ByteArrayInputStream(bytes), bytes.length, "application/json", Map.of("sha256", hash, "size", Integer.toString(bytes.length)));
        }
        /** 失败关闭不覆盖原始异常，残留本地文件记录类型化提示。 */
        @Override public void close() {
            for (var writer : writers.values()) try { writer.close(); } catch (IOException ex) { log.warn("index snapshot writer cleanup deferred"); }
            files.values().forEach(IndexSnapshotStore.this::delete);
        }
    }
}
