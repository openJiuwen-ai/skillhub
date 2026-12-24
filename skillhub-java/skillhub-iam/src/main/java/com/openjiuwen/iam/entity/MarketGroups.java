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
 * 群组表；一律私有，仅群主邀请成员入组；无标签、无软删，删除即物理删
 * <p>对应表：market_groups</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_groups")
public class MarketGroups implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 群组 ID，ULID（时间有序字符串） */
    @TableId(value = "group_id", type = IdType.ASSIGN_ID)
    private String groupId;

    /** 群组名称 */
    @TableField("name")
    private String name;

    /** 群组描述 */
    @TableField("description")
    private String description;

    /** 群主用户 ID，关联 users.user_id（唯一群主，无管理员） */
    @TableField("owner_id")
    private String ownerId;

    /** 群组分类：app 应用群组 / agent 智能体群组 / user 用户群组（唯一分类） */
    @TableField("group_type")
    private String groupType;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

    /** 更新时间（北京时间） */
    @TableField("update_time")
    private LocalDateTime updateTime;

}
