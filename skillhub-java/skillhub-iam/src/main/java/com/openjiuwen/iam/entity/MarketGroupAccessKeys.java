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
 * 群组访问密钥，群组级、不绑定成员；存完整明文、展示脱敏；删除即失效，无过期
 * <p>对应表：market_group_access_keys</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_group_access_keys")
public class MarketGroupAccessKeys implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 密钥记录 ID，ULID（时间有序字符串） */
    @TableId(value = "access_key_id", type = IdType.ASSIGN_ID)
    private String accessKeyId;

    /** 所属群组 ID，关联 market_groups.group_id */
    @TableField("group_id")
    private String groupId;

    /** 密钥名称，便于识别，如 数据平台组-CI */
    @TableField("name")
    private String name;

    /** 完整密钥明文，如 skh_u_xxxxxxxx；展示时脱敏（前 8 后 4） */
    @TableField("key_value")
    private String keyValue;

    /** 最近使用时间（北京时间） */
    @TableField("last_used_at")
    private LocalDateTime lastUsedAt;

    /** 创建人用户 ID，关联 users.user_id（群主） */
    @TableField("created_by")
    private String createdBy;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
