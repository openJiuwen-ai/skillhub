package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 当前用户未读通知计数响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NotificationUnreadCountResponse {

    /** 未读通知数量 */
    private long unreadCount;
}
