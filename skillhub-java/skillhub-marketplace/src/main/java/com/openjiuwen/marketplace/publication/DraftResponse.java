package com.openjiuwen.marketplace.publication;

import com.openjiuwen.common.enums.*;

/**
 * 草稿保存结果；不返回对象Key、包内正文或下载链接，也不包含送审结果。
 * @param assetId 新建或复用的资产ID
 * @param versionId 新增草稿版本ID
 * @param assetType 管线识别的六类资产类型
 * @param name 包内资产标识
 * @param version 包内三段版本号
 * @param moderationStatus 固定为DRAFT
 * @param publishResult 固定为pending，不代表已送审
 * @param fileCount 包内普通文件数量
 * @param size 原始ZIP字节数
 * @param sha256 整包SHA-256
 */
public record DraftResponse(String assetId, String versionId, AssetType assetType, String name, String version,
        ModerationStatus moderationStatus, PublishResult publishResult, int fileCount, long size, String sha256) { }
