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
 * 群组成员表；仅群主可增删成员；角色/邀请人/名称快照均不落库
 * <p>对应表：market_group_members</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_group_members")
public class MarketGroupMembers implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 成员记录 ID，ULID（时间有序字符串） */
    @TableId(value = "member_id", type = IdType.ASSIGN_ID)
    private String memberId;

    /** 群组 ID，关联 market_groups.group_id */
    @TableField("group_id")
    private String groupId;

    /** 成员用户 ID，关联 users.user_id */
    @TableField("user_id")
    private String userId;

    /** 加入时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
