package com.openjiuwen.distribution.search.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.search.SearchFilter;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.lucene.analysis.cn.smart.SmartChineseAnalyzer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;

/** 真正的Lucene BM25和中英文分词；查询文本按普通词项处理，不执行用户查询语法。 */
@Slf4j
@Component
@ConditionalOnProperty(name = "skillhub.search.enabled", havingValue = "true")
public class LuceneBm25Index implements Bm25IndexClient, AutoCloseable {
    private final SearchProperties properties;
    private final ObjectMapper mapper;
    private final Path root;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private State state;
    private volatile boolean initialized;
    /** 本项维护本节点工作视图；持久快照由后续索引构建任务通过replaceAll装载。 */
    public LuceneBm25Index(SearchProperties properties, ObjectMapper mapper) {
        this.properties = properties; this.mapper = mapper; root = Path.of(properties.getLocalDirectory()).toAbsolutePath().normalize();
        try { Files.createDirectories(root); state = createState(); }
        catch (IOException ex) { throw unavailable(); }
    }
    /** 只有成功写入或装载后才宣告可用。 */
    @Override public boolean isReady() { return initialized; }
    /** 更新后提交及刷新，已有资产不会产生重复召回项。 */
    @Override public void upsert(List<SearchDocument> documents) {
        if (documents == null || documents.size() > 100) throw new BizException(CommonErrorCode.PARAM_INVALID);
        if (documents.isEmpty()) return;
        if (documents.stream().anyMatch(doc -> doc == null || !properties.getEmbeddingModel().equals(doc.modelVersion()))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "BM25文档模型与当前配置不一致");
        }
        lock.writeLock().lock();
        try { for (var document : documents) write(state, document); commit(state); initialized = true; }
        catch (IOException ex) { throw unavailable(); }
        finally { lock.writeLock().unlock(); }
    }
    /** 删除不改变冷节点状态；读查询在刷新后立即看不到已删除文档。 */
    @Override public void delete(Collection<String> assetIds) {
        if (assetIds == null || assetIds.size() > 100 || assetIds.stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,50}"))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID);
        }
        if (assetIds.isEmpty()) return;
        lock.writeLock().lock();
        try { for (String id : assetIds) state.writer.deleteDocuments(new Term("asset_id", id)); commit(state); }
        catch (IOException ex) { throw unavailable(); }
        finally { lock.writeLock().unlock(); }
    }
    /** 同一分词器用于入库和查询；模型、类型、可见性、分类均为精确过滤。 */
    @Override public List<RecallHit> search(String text, SearchFilter filter, int limit) {
        if (text == null || text.isBlank() || text.length() > 512 || filter == null || limit < 1 || limit > 50) throw new BizException(CommonErrorCode.PARAM_INVALID);
        if (!initialized) throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "BM25索引尚未加载");
        lock.readLock().lock(); IndexSearcher searcher = null;
        try {
            var words = new BooleanQuery.Builder(); int count = 0;
            try (var tokens = state.analyzer.tokenStream("text", text)) {
                var term = tokens.addAttribute(CharTermAttribute.class); tokens.reset();
                while (tokens.incrementToken()) {
                    if (count++ < 128) words.add(new TermQuery(new Term("text", term.toString())), BooleanClause.Occur.SHOULD);
                }
                tokens.end();
            }
            if (count == 0) return List.of();
            var combined = new BooleanQuery.Builder().add(words.build(), BooleanClause.Occur.MUST);
            if (filter.assetType() != null) exact(combined, "asset_type", filter.assetType().getCode());
            if (filter.visibility() != null) exact(combined, "visibility", filter.visibility().getCode());
            if (filter.categoryId() != null) exact(combined, "category_id", filter.categoryId());
            exact(combined, "model_version", properties.getEmbeddingModel());
            searcher = state.manager.acquire(); var top = searcher.search(combined.build(), limit);
            List<RecallHit> hits = new ArrayList<>();
            for (var score : top.scoreDocs) hits.add(new RecallHit(searcher.storedFields().document(score.doc).get("asset_id"), score.score));
            return List.copyOf(hits);
        } catch (IOException ex) { throw unavailable(); }
        finally { release(searcher); lock.readLock().unlock(); }
    }
    /** 快照只包含活文档；调用方不可在回调内修改同一索引，以免读写锁升级。 */
    @Override public void visit(Consumer<SearchDocument> consumer) {
        Objects.requireNonNull(consumer); lock.readLock().lock(); IndexSearcher searcher = null;
        try {
            searcher = state.manager.acquire(); var reader = searcher.getIndexReader(); var live = MultiBits.getLiveDocs(reader);
            var stored = reader.storedFields();
            for (int id = 0; id < reader.maxDoc(); id++) if (live == null || live.get(id)) {
                consumer.accept(mapper.readValue(stored.document(id).get("payload"), SearchDocument.class));
            }
        } catch (IOException ex) { throw unavailable(); }
        finally { release(searcher); lock.readLock().unlock(); }
    }
    /** 隔离构建后切换，损坏数据、解析异常或IO失败均不会覆盖原可用索引。 */
    @Override public void replaceAll(Consumer<Consumer<SearchDocument>> source) {
        Objects.requireNonNull(source); State replacement = null; boolean installed = false;
        try {
            replacement = createState(); State target = replacement;
            source.accept(document -> { try { write(target, document); } catch (IOException ex) { throw unavailable(); } });
            commit(replacement); lock.writeLock().lock();
            try { var old = state; state = replacement; initialized = true; installed = true; dispose(old); }
            finally { lock.writeLock().unlock(); }
        } catch (IOException ex) { throw unavailable(); }
        finally { if (!installed && replacement != null) dispose(replacement); }
    }
    /** 固定字段映射，payload仅供快照导出，不参与分词或HTTP响应。 */
    private void write(State target, SearchDocument value) throws IOException {
        if (!properties.getEmbeddingModel().equals(value.modelVersion())) throw new BizException(CommonErrorCode.PARAM_INVALID, "BM25文档模型与当前配置不一致");
        var doc = new Document();
        doc.add(new StringField("asset_id", value.assetId(), Field.Store.YES));
        doc.add(new StringField("asset_type", value.assetType().getCode(), Field.Store.NO));
        doc.add(new StringField("visibility", value.visibility().getCode(), Field.Store.NO));
        doc.add(new StringField("category_id", value.categoryId(), Field.Store.NO));
        doc.add(new StringField("model_version", value.modelVersion(), Field.Store.NO));
        doc.add(new TextField("text", value.retrievalText(), Field.Store.NO)); doc.add(new StoredField("payload", mapper.writeValueAsString(value)));
        target.writer.updateDocument(new Term("asset_id", value.assetId()), doc);
    }
    /** 词项过滤不解释Lucene表达式。 */
    private void exact(BooleanQuery.Builder query, String field, String value) { query.add(new TermQuery(new Term(field, value)), BooleanClause.Occur.FILTER); }
    /** 提交后同步刷新读视图。 */
    private void commit(State target) throws IOException { target.writer.commit(); target.manager.maybeRefreshBlocking(); }
    /** 创建组件拥有的隔离目录，设置真正的BM25评分。 */
    private State createState() throws IOException {
        Path path = Files.createTempDirectory(root, "index-"); var analyzer = new SmartChineseAnalyzer();
        Directory directory = null; IndexWriter writer = null;
        try {
            directory = FSDirectory.open(path); writer = new IndexWriter(directory, new IndexWriterConfig(analyzer).setSimilarity(new BM25Similarity()));
            return new State(path, analyzer, directory, writer, new SearcherManager(writer, new SearcherFactory()));
        } catch (IOException | RuntimeException ex) {
            if (writer != null) try { writer.close(); } catch (IOException ignored) { log.warn("BM25 failed writer cleanup"); }
            if (directory != null) try { directory.close(); } catch (IOException ignored) { log.warn("BM25 failed directory cleanup"); }
            analyzer.close(); cleanup(path); throw ex;
        }
    }
    /** 必须在持有当前状态读锁时释放，防止释放到已切换的SearcherManager。 */
    private void release(IndexSearcher searcher) {
        if (searcher != null) try { state.manager.release(searcher); } catch (IOException ex) { log.warn("BM25 reader release failed"); }
    }
    /** 关闭一整组旧资源后清理自己的临时工作目录。 */
    private void dispose(State old) {
        try { old.manager.close(); } catch (IOException ex) { log.warn("BM25 manager close failed"); }
        try { old.writer.close(); } catch (IOException ex) { log.warn("BM25 writer close failed"); }
        try { old.directory.close(); } catch (IOException ex) { log.warn("BM25 directory close failed"); }
        old.analyzer.close(); cleanup(old.path);
    }
    /** 不接受外部路径，不跟随符号链接，仅处理当前组件创建的子目录。 */
    private void cleanup(Path owned) {
        if (!owned.toAbsolutePath().normalize().startsWith(root) || !owned.getFileName().toString().startsWith("index-")) {
            throw new IllegalStateException("索引目录不属于当前组件");
        }
        try (var paths = Files.walk(owned)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException ex) { log.warn("BM25 temporary cleanup deferred type={}", ex.getClass().getSimpleName()); }
    }
    /** 应用关闭释放文件句柄，本地目录可由下一次快照重新生成。 */
    @Override @PreDestroy public void close() {
        lock.writeLock().lock();
        try { initialized = false; if (state != null) { dispose(state); state = null; } }
        finally { lock.writeLock().unlock(); }
    }
    /** 不暴露服务器文件路径。 */
    private BizException unavailable() { return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "关键词索引暂时不可用"); }
    /** 可整体切换和关闭的一组Lucene资源。 */
    private record State(Path path, SmartChineseAnalyzer analyzer, Directory directory, IndexWriter writer, SearcherManager manager) { }
}
