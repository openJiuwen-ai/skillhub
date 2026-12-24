package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 站内通知列表项。
 *
 * <p>返回通知的业务类型、标题/正文、未读状态与时间信息；仅返回当前登录用户自己的通知。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NotificationListItemResponse {

    /** 通知 ID */
    private String notificationId;

    /** 接收人用户 ID */
    private String userId;

    /** 通知类型：review 审核 / group 群组 / system 系统 */
    private String type;

    /** 通知标题 */
    private String title;

    /** 通知正文 */
    private String content;

    /** 是否已读：0 未读 / 1 已读 */
    private Integer isRead;

    /** 阅读时间（北京时间） */
    private LocalDateTime readAt;

    /** 创建时间（北京时间） */
    private LocalDateTime createTime;
}
