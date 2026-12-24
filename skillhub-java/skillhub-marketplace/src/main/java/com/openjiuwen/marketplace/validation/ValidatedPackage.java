package com.openjiuwen.marketplace.validation;

import java.io.InputStream;
import java.util.Objects;

/** 已校验包及其资源句柄。调用方消费图标等条目后必须关闭，条目流应先于包关闭。 */
public final class ValidatedPackage implements AutoCloseable {
    private final PackageArchive archive;
    private final PackageValidationResult result;
    private final String root;

    /** 将成功结果与本次独立归档绑定，构造仅供管线使用。 */
    ValidatedPackage(PackageArchive archive, PackageValidationResult result, String root) {
        this.archive = Objects.requireNonNull(archive);
        this.result = Objects.requireNonNull(result);
        this.root = root;
    }

    /** 获取不含文件内容的不可变结果。 */
    public PackageValidationResult result() {
        return result;
    }

    /** 只允许打开本次成功结果中的文件，供图标上传等复用，调用者负责关闭流。 */
    public InputStream openFile(String relativePath) {
        boolean known = result.files().stream().anyMatch(file -> file.path().equals(relativePath));
        if (!known) {
            throw new IllegalArgumentException("文件不在校验结果中");
        }
        return archive.open(PackageLayout.join(root, relativePath));
    }

    /** 关闭归档并清理本次临时文件，不删除调用方的 MinIO 暂存对象。 */
    @Override
    public void close() {
        archive.close();
    }
}
