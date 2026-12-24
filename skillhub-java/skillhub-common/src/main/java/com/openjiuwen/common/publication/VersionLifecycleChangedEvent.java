package com.openjiuwen.common.publication;

import com.openjiuwen.common.enums.PublishResult;

/**
 * 版本发布状态变更事务事件，供治理模块提交前写审计；不携带存储对象或凭据。
 * @param assetId 所属资产ID
 * @param versionId 目标版本ID
 * @param name 资产包名快照
 * @param displayName 资产显示名快照
 * @param version 目标版本号
 * @param previousResult 修改前的发布结果
 * @param publishResult 修改后的发布结果
 * @param operatorId 可信登录操作者ID，不能使用客户端传值或资产作者冒充操作者
 */
public record VersionLifecycleChangedEvent(String assetId, String versionId, String name, String displayName,
        String version, PublishResult previousResult, PublishResult publishResult, String operatorId) { }
