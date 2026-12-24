package com.openjiuwen.iam.entity;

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
 * 群组资产上传审核表：普通用户把技能传到群组先落 pending，群主点通过后写 market_group_skill_grants，资产才对群成员可见
 * <p>对应表：market_group_asset_approvals</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_group_asset_approvals")
public class MarketGroupAssetApprovals implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 审核单 ID，ULID（时间有序字符串） */
    @TableId(value = "approval_id", type = IdType.ASSIGN_ID)
    private String approvalId;

    /** 目标群组 ID，关联 market_groups.group_id */
    @TableField("group_id")
    private String groupId;

    /** 上传的技能资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 上传的版本 ID，关联 market_asset_versions.version_id */
    @TableField("version_id")
    private String versionId;

    /** 上传人用户 ID，关联 users.user_id（群成员） */
    @TableField("applicant_id")
    private String applicantId;

    /** 审批状态：pending 待群主审批 / approved 通过 / rejected 驳回 */
    @TableField("status")
    private String status;

    /** 驳回原因，仅 rejected 时非空 */
    @TableField("reject_reason")
    private String rejectReason;

    /** 审批人用户 ID，关联 users.user_id（群主） */
    @TableField("reviewer_id")
    private String reviewerId;

    /** 审批时间（北京时间） */
    @TableField("review_time")
    private LocalDateTime reviewTime;

    /** 上传时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
