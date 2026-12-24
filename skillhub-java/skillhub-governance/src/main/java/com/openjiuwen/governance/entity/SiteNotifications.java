package com.openjiuwen.governance.entity;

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
 * 站内通知；保留 90 天
 * <p>对应表：site_notifications</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("site_notifications")
public class SiteNotifications implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 通知 ID，ULID（时间有序字符串） */
    @TableId(value = "notification_id", type = IdType.ASSIGN_ID)
    private String notificationId;

    /** 接收人用户 ID，关联 users.user_id */
    @TableField("user_id")
    private String userId;

    /** 通知类型：review 审核 / group 群组 / system 系统 */
    @TableField("type")
    private String type;

    /** 通知标题 */
    @TableField("title")
    private String title;

    /** 通知正文 */
    @TableField("content")
    private String content;

    /** 是否已读：0 未读 / 1 已读 */
    @TableField("is_read")
    private Integer isRead;

    /** 阅读时间（北京时间） */
    @TableField("read_at")
    private LocalDateTime readAt;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
