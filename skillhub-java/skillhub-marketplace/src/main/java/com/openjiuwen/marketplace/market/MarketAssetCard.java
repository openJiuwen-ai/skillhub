package com.openjiuwen.marketplace.market;

import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.ModerationStatus;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 公开市场、本人草稿或废弃资产管理卡片，不暴露持久化实体、对象Key、源码或凭据。
 * @param assetId 资产ID
 * @param name 包名
 * @param displayName 显示名称
 * @param description 资产简介
 * @param assetType 六类资产公共编码
 * @param categoryId 分类ID
 * @param categoryName 分类名，缺失时为空
 * @param tags 完整标签数组
 * @param publisherId 发布者ID
 * @param publisherName 公开展示名，缺失时为空
 * @param versionId 正常为有效版本ID，草稿为最新未送审草稿，废弃为最新保留版本，无版本时为空
 * @param version 对应版本号，草稿版本不表示对外有效版本
 * @param createTime 创建时间，北京时间
 * @param updateTime 正常模式为资产更新时间，草稿模式为草稿更新时间，北京时间
 * @param lifecycle 数据库中资产的真实生命周期
 * @param moderationStatus 所展示版本的实际审核状态
 */
public record MarketAssetCard(String assetId, String name, String displayName, String description, AssetType assetType,
                               String categoryId, String categoryName, List<String> tags, String publisherId,
                               String publisherName, String versionId, String version,
                               LocalDateTime createTime, LocalDateTime updateTime, Lifecycle lifecycle, ModerationStatus moderationStatus) {
    /** 防止调用方修改批量组装后的标签。 */
    public MarketAssetCard { tags = List.copyOf(tags); }
}
