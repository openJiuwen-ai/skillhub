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
 * 登录令牌；一次登录一行，明文 token 唯一；请求刷新 last_active_at；空闲超过 7 天由定时任务删行；登出/踢人直接删行；厂商 access_token 用完即弃、不落库
 * <p>对应表：user_tokens</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("user_tokens")
public class UserTokens implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 令牌 ID，ULID（时间有序字符串） */
    @TableId(value = "token_id", type = IdType.ASSIGN_ID)
    private String tokenId;

    /** 用户 ID，关联 users.user_id */
    @TableField("user_id")
    private String userId;

    /** 登录令牌，明文存储；一次登录一条，前端每次请求携带 */
    @TableField("token")
    private String token;

    /** 登录来源：gitcode / github / agentos */
    @TableField("provider")
    private String provider;

    /** 登录 IP */
    @TableField("ip")
    private String ip;

    /** 最后活跃时间（北京时间），每次请求异步批量刷新（同一令牌 5 分钟内最多刷一次） */
    @TableField("last_active_at")
    private LocalDateTime lastActiveAt;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
