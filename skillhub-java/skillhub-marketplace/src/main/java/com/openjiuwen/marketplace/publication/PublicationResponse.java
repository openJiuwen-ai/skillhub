package com.openjiuwen.marketplace.publication;

import com.openjiuwen.common.enums.*;

/**
 * 受理送审结果，不包含存储Key、配置正文或凭据。
 * @param assetId 创建或复用的资产ID
 * @param versionId 新版本ID
 * @param reviewRecordId 本次审核ID
 * @param assetType 实际识别的六类编码
 * @param name 包内标识名
 * @param version 包内三段版本号
 * @param moderationStatus 初始PENDING
 * @param publishResult 初始pending
 * @param reviewStatus 初始scanning，不等于已经审核通过
 * @param fileCount 包内普通文件数量
 * @param size 原始ZIP字节数
 * @param sha256 整包摘要，不是单文件摘要
 */
public record PublicationResponse(String assetId, String versionId, String reviewRecordId, AssetType assetType,
        String name, String version, ModerationStatus moderationStatus, PublishResult publishResult,
        ReviewStatus reviewStatus, int fileCount, long size, String sha256) { }
