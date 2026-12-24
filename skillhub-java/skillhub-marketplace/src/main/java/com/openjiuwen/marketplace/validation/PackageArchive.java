package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.InputStreamStatistics;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.*;
import java.util.zip.CRC32;

/** 单次校验持有的有界 ZIP 归档。只读取条目，不将不可信路径解压到文件系统。 */
@Slf4j
final class PackageArchive implements AutoCloseable {
    /** 当前调用独占的临时 ZIP，不使用包内路径创建本地文件。 */
    private final Path temporary;
    /** 中央目录读取器，生命周期与临时文件一致。 */
    private final ZipFile zip;
    /** 保留原层级的安全条目索引。 */
    private final Map<String, ZipArchiveEntry> entries = new LinkedHashMap<>();
    /** 已完整读取并通过 CRC 的文件清单。 */
    private final Map<String, PackageFileInfo> files = new LinkedHashMap<>();
    /** 只包含脱敏定位信息的策略提示。 */
    private final List<ValidationIssue> warnings = new ArrayList<>();
    /** 原始 ZIP 字节数与摘要，用于回执核验。 */
    private final long size;
    private final String sha256;
    /** 保证关闭和清理幂等。 */
    private boolean closed;

    /** 打开本次本地副本，所有异常路径均由 open 清理文件。 */
    private PackageArchive(Path temporary, long size, String sha256) throws IOException {
        this.temporary = temporary;
        this.size = size;
        this.sha256 = sha256;
        this.zip = ZipFile.builder().setPath(temporary).get();
    }

    /** 有界复制调用方流并验证中央目录、实际解压量、CRC 和文件指纹，原输入流由调用方关闭。 */
    static PackageArchive read(InputStream input, PackageValidationProperties limits) {
        Objects.requireNonNull(input, "input");
        Path temp = null;
        PackageArchive archive = null;
        boolean copied = false;
        try {
            temp = Files.createTempFile("skillhub-validation-", ".zip");
            MessageDigest digest = digest();
            long size = 0;
            byte[] magic = new byte[4];
            try (var output = Files.newOutputStream(temp)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (size + count > limits.getMaxCompressedBytes()) {
                        throw invalid("ZIP_SIZE", "", "file", "ZIP 压缩体积超过上限");
                    }
                    for (int i = 0; i < count && size + i < 4; i++) {
                        magic[(int) size + i] = buffer[i];
                    }
                    size += count;
                    digest.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
            }
            copied = true;
            if (!Arrays.equals(magic, new byte[]{'P', 'K', 3, 4})) {
                throw invalid("ZIP_MAGIC", "", "file", "必须是非空标准 ZIP 文件");
            }
            ZipDirectoryGuard.check(temp, size, limits.getMaxEntries());
            archive = new PackageArchive(temp, size, HexFormat.of().formatHex(digest.digest()));
            archive.inspect(limits);
            return archive;
        } catch (IOException ex) {
            if (!copied) {
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "上传流或校验临时文件暂时不可用");
            }
            throw invalid("ZIP_READ", "", "file", "无法完整读取 ZIP，请检查文件是否损坏");
        } finally {
            // 成功时由 ValidatedPackage 持有，失败时清理自己的副本。
            if (archive == null || archive.files.isEmpty()) {
                if (archive != null) {
                    archive.close();
                } else {
                    delete(temp);
                }
            }
        }
    }

    /** 先检查全部路径再读取正文，避免重复名称、软链接和父目录冲突产生不同解释。 */
    private void inspect(PackageValidationProperties limits) throws IOException {
        boolean success = false;
        try {
            Set<String> names = new HashSet<>();
            Map<String, ZipArchiveEntry> portableEntries = new HashMap<>();
            var enumeration = zip.getEntries();
            while (enumeration.hasMoreElements()) {
                var entry = enumeration.nextElement();
                // Commons 会规范化部分反斜杠，必须在规范化前检查原始 ZIP 名称。
                byte[] rawName = entry.getRawName();
                if (rawName != null) {
                    for (byte value : rawName) {
                        if (value == '\\') throw invalid("ZIP_PATH", "", "path", "包内路径不能包含反斜杠");
                    }
                }
                String path = safePath(entry.getName(), entry.isDirectory());
                if (entries.size() >= limits.getMaxEntries()) {
                    throw invalid("ZIP_ENTRIES", "", "file", "ZIP 条目数量超过上限");
                }
                // NFC + 忽略大小写去重，保证跨平台导入时路径含义一致。
                if (!names.add(portablePath(path))) {
                    throw invalid("ZIP_DUPLICATE", path, "path", "存在重复或大小写冲突的路径");
                }
                int unixType = entry.getUnixMode() & 0170000;
                if (entry.isUnixSymlink() || (unixType != 0 && unixType != 0100000 && unixType != 0040000)
                        || (unixType == 0040000 && !entry.isDirectory())
                        || (unixType == 0100000 && entry.isDirectory())
                        || entry.getGeneralPurposeBit().usesEncryption() || !zip.canReadEntryData(entry)
                        || (entry.getMethod() != 0 && entry.getMethod() != 8)) {
                    throw invalid("ZIP_ENTRY_TYPE", path, "file", "不支持链接、特殊文件、加密或该压缩方式");
                }
                entries.put(path, entry);
                portableEntries.put(portablePath(path), entry);
            }
            for (String path : entries.keySet()) {
                int slash = path.indexOf('/');
                while (slash >= 0) {
                    var parent = portableEntries.get(portablePath(path.substring(0, slash)));
                    if (parent != null && !parent.isDirectory()) {
                        throw invalid("ZIP_PATH", path, "path", "文件与目录路径冲突");
                    }
                    slash = path.indexOf('/', slash + 1);
                }
            }
            checkLocalHeaders();
            long expanded = 0;
            long compressed = 0;
            for (var item : entries.entrySet()) {
                var entry = item.getValue();
                if (entry.isDirectory()) {
                    if (entry.getSize() != 0) {
                        throw invalid("ZIP_DIRECTORY", item.getKey(), "file", "目录条目不能携带文件内容");
                    }
                    continue;
                }
                if (files.size() >= limits.getMaxFiles()) {
                    throw invalid("ZIP_FILES", "", "file", "包内文件数量超过上限");
                }
                String path = item.getKey();
                ContentSecurityScanner scanner = new ContentSecurityScanner(path);
                MessageDigest digest = digest();
                CRC32 crc = new CRC32();
                long actual = 0;
                long usedCompressed = 0;
                try (var stream = zip.getInputStream(entry)) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        actual += count;
                        expanded += count;
                        if (expanded > limits.getMaxUncompressedBytes()) {
                            throw invalid("ZIP_EXPANDED_SIZE", path, "file", "实际解压体积超过上限");
                        }
                        usedCompressed = stream instanceof InputStreamStatistics stats ? stats.getCompressedCount() : actual;
                        if (actual > Math.max(1, usedCompressed) * limits.getMaxCompressionRatio()) {
                            throw invalid("ZIP_RATIO", path, "file", "压缩比超过上限");
                        }
                        digest.update(buffer, 0, count);
                        crc.update(buffer, 0, count);
                        scanner.accept(buffer, count);
                    }
                }
                if (actual != entry.getSize() || crc.getValue() != entry.getCrc()) {
                    throw invalid("ZIP_INTEGRITY", path, "file", "文件长度或 CRC 校验失败");
                }
                compressed += usedCompressed;
                files.put(path, new PackageFileInfo(path, actual, HexFormat.of().formatHex(digest.digest()),
                        contentType(path), false));
                warnings.addAll(scanner.warnings());
            }
            if (files.isEmpty() || expanded > Math.max(1, compressed) * limits.getMaxCompressionRatio()) {
                throw invalid("ZIP_RATIO", "", "file", "空包或整包压缩比超过上限");
            }
            success = true;
        } finally {
            if (!success) {
                close();
            }
        }
    }

    /** 对照本地文件头与中央目录并拒绝数据区重叠，避免不同 ZIP 读取器解释出不同路径。 */
    private void checkLocalHeaders() throws IOException {
        long previousEnd = 0;
        var sorted = entries.values().stream().sorted(Comparator.comparingLong(ZipArchiveEntry::getLocalHeaderOffset)).toList();
        try (var channel = FileChannel.open(temporary, StandardOpenOption.READ)) {
            for (var entry : sorted) {
                long offset = entry.getLocalHeaderOffset();
                if (offset < previousEnd || offset > size - 30) {
                    throw invalid("ZIP_LOCAL_HEADER", "", "file", "ZIP 本地文件头越界或数据区重叠");
                }
                ByteBuffer header = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
                readFully(channel, header, offset);
                int flags = Short.toUnsignedInt(header.getShort(6));
                int method = Short.toUnsignedInt(header.getShort(8));
                int nameLength = Short.toUnsignedInt(header.getShort(26));
                int extraLength = Short.toUnsignedInt(header.getShort(28));
                long dataOffset = offset + 30 + nameLength + extraLength;
                if (header.getInt(0) != 0x04034b50 || (flags & 1) != 0 || method != entry.getMethod()
                        || ((flags & 2048) != 0) != entry.getGeneralPurposeBit().usesUTF8ForNames()
                        || dataOffset != entry.getDataOffset() || dataOffset > size
                        || entry.getCompressedSize() < 0 || entry.getCompressedSize() > size - dataOffset) {
                    throw invalid("ZIP_LOCAL_HEADER", "", "file", "ZIP 本地文件头与中央目录不一致");
                }
                ByteBuffer name = ByteBuffer.allocate(nameLength);
                readFully(channel, name, offset + 30);
                if (!Arrays.equals(name.array(), entry.getRawName())
                        || ((flags & 8) == 0 && Integer.toUnsignedLong(header.getInt(14)) != entry.getCrc())) {
                    throw invalid("ZIP_LOCAL_HEADER", "", "file", "ZIP 路径或 CRC 声明不一致");
                }
                previousEnd = dataOffset + entry.getCompressedSize();
            }
        }
    }

    /** 按固定偏移完整读取短头部，截断归档统一按损坏处理。 */
    private static void readFully(FileChannel channel, ByteBuffer target, long offset) throws IOException {
        while (target.hasRemaining()) {
            int count = channel.read(target, offset + target.position());
            if (count < 0) throw new java.io.EOFException("ZIP header truncated");
        }
    }

    /** 校验包内路径和清单引用，不接受反斜杠、点路径、控制字符与绝对路径。 */
    static String safePath(String value, boolean directory) {
        String path = directory && value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        if (path.isEmpty() || path.length() > 512 || path.startsWith("/") || path.contains("\\")
                || path.contains(":") || path.chars().anyMatch(c -> c < 32 || c == 127)
                || Arrays.stream(path.split("/", -1)).anyMatch(p -> p.isEmpty() || p.equals(".") || p.equals("..")
                        || p.endsWith(".") || p.endsWith(" ") || p.matches("(?i)(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?"))) {
            throw invalid("ZIP_PATH", "", "path", "包内路径非法或存在目录穿越");
        }
        return path;
    }

    /** 跨平台路径比较不改变清单展示的原始层级。 */
    private static String portablePath(String path) {
        return Normalizer.normalize(path, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    /** 打开已登记的文件，归档关闭后不允许继续使用。 */
    InputStream open(String path) {
        if (closed) {
            throw new IllegalStateException("校验包已关闭");
        }
        var entry = entries.get(path);
        if (entry == null || entry.isDirectory()) {
            throw invalid("REFERENCE_MISSING", path, "file", "引用的文件不存在");
        }
        try {
            return zip.getInputStream(entry);
        } catch (IOException ex) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "校验临时文件读取失败");
        }
    }

    /** 在已验证的 ZIP 命名空间中判断文件或非空目录引用。 */
    boolean contains(String path, boolean directory) {
        return directory ? files.keySet().stream().anyMatch(p -> p.startsWith(path + "/")) : files.containsKey(path);
    }

    /** 返回只读文件列表，保留 ZIP 层级。 */
    Collection<PackageFileInfo> files() { return Collections.unmodifiableCollection(files.values()); }
    /** 返回已经去除凭据正文的静态检查提示。 */
    List<ValidationIssue> warnings() { return List.copyOf(warnings); }
    /** ZIP 原始字节数。 */
    long size() { return size; }
    /** ZIP 原始字节 SHA-256。 */
    String sha256() { return sha256; }

    /** 按扩展名提供清单 MIME，不作为安全判断依据。 */
    private static String contentType(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".yaml") || lower.endsWith(".yml")) return "application/yaml";
        if (lower.endsWith(".md")) return "text/markdown";
        if (lower.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    /** 创建 JDK 必备摘要算法，缺失属于运行环境错误。 */
    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256 不可用", ex); }
    }

    /** 统一构造不包含异常正文的可定位错误。 */
    static PackageValidationException invalid(String rule, String file, String field, String message) {
        return new PackageValidationException(rule, file, field, message);
    }

    /** 幂等关闭并删除自己的临时文件，清理失败不覆盖原业务错误。 */
    @Override
    public void close() {
        if (!closed) {
            closed = true;
            try { zip.close(); }
            catch (IOException ex) { log.warn("package archive close failed type={}", ex.getClass().getSimpleName()); }
            delete(temporary);
        }
    }

    /** 删除内部创建的固定临时文件，不拼接任何包内路径。 */
    private static void delete(Path path) {
        if (path != null) {
            try { Files.deleteIfExists(path); }
            catch (IOException ex) { log.warn("package temporary cleanup failed type={}", ex.getClass().getSimpleName()); }
        }
    }
}
