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
 * 审核登记与真相源；同一版本可多次送审（驳回后重发），取最新一条为准；通过后版本锁定不再送审；通过无备注、驳回必填 reject_reason；扫描明细见 market_asset_scans
 * <p>对应表：market_review_records</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_review_records")
public class MarketReviewRecords implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 登记 ID，ULID（时间有序字符串） */
    @TableId(value = "review_record_id", type = IdType.ASSIGN_ID)
    private String reviewRecordId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 版本 ID，关联 market_asset_versions.version_id；同一版本被驳回后可重新送审，本表允许多行，按 create_time 取最新 */
    @TableField("version_id")
    private String versionId;

    /** 使用的模板 ID 快照，关联 market_review_flows.flow_id（模板分组 ID）；空=默认纯人工 */
    @TableField("flow_id")
    private String flowId;

    /** 模板名快照 */
    @TableField("flow_name")
    private String flowName;

    /** 状态：scanning 扫描中 / pending 待审核 / approved 通过 / rejected 驳回 */
    @TableField("status")
    private String status;

    /** 审核人用户 ID，关联 users.user_id（通过/驳回时写入） */
    @TableField("reviewer_id")
    private String reviewerId;

    /** 驳回原因，仅 rejected 时非空；通过不写备注 */
    @TableField("reject_reason")
    private String rejectReason;

    /** 审结时间（北京时间） */
    @TableField("reviewed_at")
    private LocalDateTime reviewedAt;

    /** 创建人用户 ID，关联 users.user_id（送审人/发布者） */
    @TableField("created_by")
    private String createdBy;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

    /** 最后修改人用户 ID，关联 users.user_id（审核员；系统流转为空） */
    @TableField("update_by")
    private String updateBy;

    /** 更新时间（北京时间） */
    @TableField("update_time")
    private LocalDateTime updateTime;

}
