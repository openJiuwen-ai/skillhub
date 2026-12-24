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
 * 群组技能授权：version_id NULL=全部版本，非空=单版本；无改绑；撤销即删行
 * <p>对应表：market_group_skill_grants</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_group_skill_grants")
public class MarketGroupSkillGrants implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 授权记录 ID，ULID（时间有序字符串） */
    @TableId(value = "grant_id", type = IdType.ASSIGN_ID)
    private String grantId;

    /** 群组 ID，关联 market_groups.group_id */
    @TableField("group_id")
    private String groupId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 授权版本 ID，关联 market_asset_versions.version_id；NULL=该资产全部版本 */
    @TableField("version_id")
    private String versionId;

    /** 授权人用户 ID，关联 users.user_id（群主） */
    @TableField("created_by")
    private String createdBy;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

    /** 更新时间（北京时间） */
    @TableField("update_time")
    private LocalDateTime updateTime;

}
