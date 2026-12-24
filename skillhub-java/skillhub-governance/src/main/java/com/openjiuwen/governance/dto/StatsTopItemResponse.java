package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 统计 Top 排行项。
 *
 * <p>同一结构承载资产、群组与访问密钥三个维度；某维度不相关的字段为 null 或 0。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StatsTopItemResponse {

    /** 排名，从 1 开始 */
    private long rank;

    /** 维度：asset / group / key */
    private String dimension;

    /** 资产 ID（维度 asset） */
    private String assetId;

    /** 资产包名 / 群组名 / 密钥名 */
    private String name;

    /** 资产显示名（维度 asset） */
    private String displayName;

    /** 资产类型（维度 asset） */
    private String assetType;

    /** 资产生命周期（维度 asset） */
    private String lifecycle;

    /** 群组 ID（维度 group / key） */
    private String groupId;

    /** 群组名称（维度 group / key） */
    private String groupName;

    /** 群组类型（维度 group） */
    private String groupType;

    /** 群主用户 ID（维度 group） */
    private String ownerId;

    /** 访问密钥 ID（维度 key） */
    private String accessKeyId;

    /** 密钥创建人（维度 key） */
    private String createdBy;

    /** 下载次数（维度 asset / group） */
    private long downloads;

    /** 浏览次数（维度 asset / group） */
    private long views;

    /** 平均评分（维度 asset） */
    private double rating;

    /** 评分数量（维度 asset） */
    private long ratingCount;

    /** 成员数（维度 group） */
    private long memberCount;

    /** 授权数（维度 group） */
    private long grantCount;

    /** 密钥数（维度 group） */
    private long keyCount;

    /** 最近使用时间（维度 key） */
    private LocalDateTime lastUsedAt;

    /** 创建时间（维度 asset / group / key） */
    private LocalDateTime createTime;
}
