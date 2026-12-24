package com.openjiuwen.marketplace.review.model.internal;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 待审核队列查询结果行，用于 Mapper XML 联表查询映射。
 */
@Data
public class ReviewQueueRow {

    /** 审核登记 ID */
    private String reviewRecordId;

    /** 资产 ID */
    private String assetId;

    /** 资产名称（market_assets.display_name） */
    private String assetName;

    /** 版本号 */
    private String version;

    /** 发布人名称 */
    private String publisherName;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;

    /** 审核状态编码 */
    private String status;
}
