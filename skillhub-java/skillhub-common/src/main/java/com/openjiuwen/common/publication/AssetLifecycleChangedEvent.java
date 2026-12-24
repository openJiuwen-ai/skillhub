package com.openjiuwen.common.publication;

import com.openjiuwen.common.enums.Lifecycle;

/**
 * 资产生命周期变更事务事件；仅传递审计快照，业务状态机由资产归属模块维护。
 * @param assetId 目标资产ID
 * @param name 资产包名快照
 * @param displayName 资产显示名快照
 * @param previousLifecycle 修改前状态
 * @param lifecycle 修改后状态
 * @param operatorId 可信登录操作者ID，不能使用客户端传值或资产发布者冒充实际操作者
 */
public record AssetLifecycleChangedEvent(String assetId, String name, String displayName,
        Lifecycle previousLifecycle, Lifecycle lifecycle, String operatorId) { }
