package com.openjiuwen.marketplace.validation;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** 在 ZIP 库分配条目对象前有界检查中央目录，支持单磁盘 ZIP/ZIP64，不信任声明的条目数。 */
final class ZipDirectoryGuard {
    /** 工具类只提供校验入口。 */
    private ZipDirectoryGuard() { }

    /** 扫描固定长度目录头并计数，不载入文件正文或任意长度条目集合。 */
    static void check(Path path, long size, int maximumEntries) throws IOException {
        try (var channel = FileChannel.open(path, StandardOpenOption.READ)) {
            int tailSize = (int) Math.min(size, 65557);
            ByteBuffer tail = read(channel, size - tailSize, tailSize);
            int end = -1;
            for (int index = tailSize - 22; index >= 0; index--) {
                if (tail.getInt(index) == 0x06054b50 && index + 22 + unsignedShort(tail, index + 20) == tailSize) {
                    end = index;
                    break;
                }
            }
            require(end >= 0, "ZIP_READ", "缺少完整 ZIP 结束记录");
            long endOffset = size - tailSize + end;
            require(unsignedShort(tail, end + 4) == 0 && unsignedShort(tail, end + 6) == 0,
                    "ZIP_DIRECTORY", "不支持分卷 ZIP");
            long count = unsignedShort(tail, end + 10);
            long directorySize = Integer.toUnsignedLong(tail.getInt(end + 12));
            long offset = Integer.toUnsignedLong(tail.getInt(end + 16));
            // 部分打包器对小包也写 ZIP64 定位记录，同时保留有效的 32 位 EOCD 字段。
            boolean hasZip64 = endOffset >= 20 && read(channel, endOffset - 20, 4).getInt(0) == 0x07064b50;
            if (hasZip64 || count == 65535 || directorySize == 0xffffffffL || offset == 0xffffffffL) {
                ByteBuffer locator = read(channel, endOffset - 20, 20);
                require(locator.getInt(0) == 0x07064b50 && locator.getInt(4) == 0 && locator.getInt(16) == 1,
                        "ZIP_DIRECTORY", "ZIP64 定位记录非法或为分卷文件");
                long zip64Offset = locator.getLong(8);
                ByteBuffer zip64 = read(channel, zip64Offset, 56);
                long recordSize = zip64.getLong(4);
                require(zip64.getInt(0) == 0x06064b50 && recordSize >= 44 && zip64Offset >= 0
                                && zip64Offset <= endOffset - 20 - 12 && recordSize == endOffset - 20 - 12 - zip64Offset
                                && zip64.getInt(16) == 0 && zip64.getInt(20) == 0,
                        "ZIP_DIRECTORY", "ZIP64 中央目录记录非法");
                count = zip64.getLong(32);
                require(count == zip64.getLong(24), "ZIP_DIRECTORY", "ZIP64 条目数量声明不一致");
                directorySize = zip64.getLong(40);
                offset = zip64.getLong(48);
                endOffset = zip64Offset;
            } else {
                require(count == unsignedShort(tail, end + 8), "ZIP_DIRECTORY", "ZIP 条目数量声明不一致");
            }
            require(count > 0 && count <= maximumEntries, "ZIP_ENTRIES", "ZIP 条目数量超过上限或为空");
            require(offset >= 0 && directorySize >= 0 && offset <= endOffset && directorySize == endOffset - offset,
                    "ZIP_DIRECTORY", "ZIP 中央目录边界非法");
            long cursor = offset;
            long actual = 0;
            while (cursor < endOffset) {
                require(++actual <= maximumEntries, "ZIP_ENTRIES", "ZIP 实际条目数量超过上限");
                require(endOffset - cursor >= 46, "ZIP_DIRECTORY", "ZIP 中央目录头被截断");
                ByteBuffer header = read(channel, cursor, 46);
                require(header.getInt(0) == 0x02014b50 && unsignedShort(header, 34) == 0,
                        "ZIP_DIRECTORY", "ZIP 中央目录签名非法或为分卷文件");
                // 条目正文之外的扩展字段也要有界，防止库加载超长名称、注释时占用过多堆内存。
                require(unsignedShort(header, 28) <= 2048 && unsignedShort(header, 30) <= 16384
                                && unsignedShort(header, 32) <= 4096,
                        "ZIP_DIRECTORY", "ZIP 名称、扩展字段或注释超过安全上限");
                long length = 46L + unsignedShort(header, 28) + unsignedShort(header, 30) + unsignedShort(header, 32);
                require(length <= endOffset - cursor, "ZIP_DIRECTORY", "ZIP 中央目录条目越界");
                cursor += length;
            }
            require(actual == count, "ZIP_DIRECTORY", "ZIP 实际条目数与声明不一致");
        }
    }

    /** 每次只读取固定头部或最大 64 KiB 尾部，先校验偏移防止整数越界。 */
    private static ByteBuffer read(FileChannel channel, long offset, int length) throws IOException {
        require(offset >= 0 && offset <= channel.size() && length <= channel.size() - offset,
                "ZIP_DIRECTORY", "ZIP 记录偏移越界");
        ByteBuffer buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) < 0) throw new EOFException("ZIP truncated");
        }
        return buffer;
    }

    /** ZIP 短整数按无符号值读取。 */
    private static int unsignedShort(ByteBuffer buffer, int offset) { return Short.toUnsignedInt(buffer.getShort(offset)); }

    /** 对所有目录格式失败使用统一包错误，提示不包含 ZIP 注释或文件正文。 */
    private static void require(boolean condition, String rule, String message) {
        if (!condition) throw PackageArchive.invalid(rule, "", "file", message);
    }
}
