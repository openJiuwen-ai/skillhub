package com.openjiuwen.marketplace.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 审核通过/驳回后的历史详情快照；列表字段为普通列，详情字段为 detail_json，不关联源表
 * <p>对应表：market_review_history_snapshots</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_review_history_snapshots")
public class MarketReviewHistorySnapshots implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 快照 ID，ULID（时间有序字符串） */
    @TableId(value = "snapshot_id", type = IdType.ASSIGN_ID)
    private String snapshotId;

    /** 审核登记 ID，逻辑关联 market_review_records.review_record_id；唯一 */
    @TableField("review_record_id")
    private String reviewRecordId;

    /** 资产 ID 快照，逻辑关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 资产显示名称快照（market_assets.display_name） */
    @TableField("asset_name")
    private String assetName;

    /** 资产类型快照（market_assets.asset_type） */
    @TableField("asset_type")
    private String assetType;

    /** 版本号快照（market_asset_versions.version） */
    @TableField("version")
    private String version;

    /** 审核流程 ID 快照，逻辑关联 market_review_flows.flow_id；纯人工审核为空 */
    @TableField("flow_id")
    private String flowId;

    /** 审核流程名称快照（market_review_flows.flow_name）；纯人工审核为空 */
    @TableField("flow_name")
    private String flowName;

    /** 发布人名称快照（users.name） */
    @TableField("publisher_name")
    private String publisherName;

    /** 审核人名称快照（users.name） */
    @TableField("reviewer_name")
    private String reviewerName;

    /** 审核结果快照：approved 通过 / rejected 驳回 */
    @TableField("status")
    private String status;

    /** 审结时间快照（北京时间） */
    @TableField("reviewed_at")
    private LocalDateTime reviewedAt;

    /** 驳回原因快照，仅驳回时非空 */
    @TableField("reject_reason")
    private String rejectReason;

    /** 送审时间快照（原审核记录 create_time） */
    @TableField("submit_time")
    private LocalDateTime submitTime;

    /** 审核记录最后更新时间快照 */
    @TableField("update_time")
    private LocalDateTime updateTime;

    /** 审核详情完整快照 JSON，不关联任何源表 */
    @TableField("detail_json")
    private String detailJson;

    /** 快照生成时间（北京时间） */
    @TableField("snapshot_time")
    private LocalDateTime snapshotTime;
}
