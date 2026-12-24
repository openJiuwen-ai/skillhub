package com.openjiuwen.common.publication;

/**
 * 上传受理的事务事件，不携带包正文、对象Key或凭据；审核执行器在提交后按审核ID恢复任务。
 * @param assetId 资产ID
 * @param versionId 新版本ID
 * @param reviewRecordId 审核登记ID，同时用作扫描runId
 * @param publisherId 当前发布者ID
 * @param name 包名
 * @param displayName 包内展示名称
 * @param version 本次版本号
 */
public record AssetPublicationSubmittedEvent(String assetId, String versionId, String reviewRecordId,
        String publisherId, String name, String displayName, String version) { }
