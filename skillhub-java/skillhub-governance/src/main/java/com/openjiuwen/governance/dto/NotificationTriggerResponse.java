package com.openjiuwen.governance.dto;

import com.openjiuwen.governance.enums.NotificationEventType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 通知事件触发响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NotificationTriggerResponse {

    /** 业务事件 ID */
    private String eventId;

    /** 事件类型 */
    private NotificationEventType eventType;

    /** 事件是否已接收；通知异步发送，发送失败不影响该结果 */
    private boolean accepted;

    /** 去重后的接收人数量 */
    private int receiverCount;

    /** 本次新接收并进入异步发送队列的接收人数量 */
    private int acceptedCount;

    /** 因同一事件已处理而跳过的接收人数量 */
    private int deduplicatedCount;
}
