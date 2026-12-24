package com.openjiuwen.marketplace.storage;

import com.openjiuwen.common.storage.StorageWriteScope;

/** 暂存包回执，仅由服务生成；摘要对应 ZIP 原始字节。 */
public record StagedArtifact(String uploadId, String key, long size, String sha256, StorageWriteScope writeScope) {
    /** 只读回执可供校验或清理使用，不拥有重新写入对象的权限。 */
    public StagedArtifact(String uploadId, String key, long size, String sha256) { this(uploadId, key, size, sha256, null); }
}
