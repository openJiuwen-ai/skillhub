package com.openjiuwen.governance.service;

import java.util.List;

/**
 * 异步通知发送消息。
 *
 * @param eventId      业务事件 ID
 * @param type         落库通知类型：review / group / system
 * @param receiverIds  去重后的接收人
 * @param title        通知标题
 * @param content      通知正文
 */
public record NotificationDispatchMessage(String eventId,
                                          String type,
                                          List<String> receiverIds,
                                          String title,
                                          String content) {
}
