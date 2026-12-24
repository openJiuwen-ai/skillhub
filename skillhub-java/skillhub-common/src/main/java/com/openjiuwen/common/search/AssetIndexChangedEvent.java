package com.openjiuwen.common.search;

import java.util.List;

/** 发布、审核、上下架、删除或元数据变更后发送；监听器只在事务提交后重新读取权威数据。 */
public record AssetIndexChangedEvent(List<String> assetIds) {
    /** 批量事件有界，删除事件也必须携带删除前的资产ID，不携带包内容或身份凭据。 */
    public AssetIndexChangedEvent {
        if (assetIds == null || assetIds.isEmpty() || assetIds.size() > 100
                || assetIds.stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,50}"))) {
            throw new IllegalArgumentException("索引事件资产ID不合法");
        }
        assetIds = assetIds.stream().distinct().toList();
    }
}
