package com.openjiuwen.distribution.download;

/** 下载完整性校验元数据，不暴露对象路径或存储端点。 */
public record ArtifactMeta(String assetId, String versionId, String version, long size, String sha256) { }
