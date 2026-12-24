package com.openjiuwen.governance.service;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.governance.entity.SiteNotifications;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 通知异步发送器。
 *
 * <p>{@code @Async} 在独立线程池执行，调用方触发事件后立即返回；每个接收人独立写入，
 * 单条通知写入失败最多重试 3 次（共 4 次尝试），仍失败则输出 {@code NOTIFICATION_ALERT} 告警日志。
 * 通知失败不会反向影响触发方业务。
 */
@Service
public class NotificationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatcher.class);

    /** 最大重试次数（不含首次尝试） */
    public static final int MAX_RETRY = 3;

    /** 重试间隔（毫秒） */
    private static final long RETRY_DELAY_MS = 100L;

    private final SiteNotificationsService siteNotificationsService;

    /**
     * 构造通知异步发送器。
     *
     * @param siteNotificationsService 站内通知表级服务
     */
    public NotificationDispatcher(SiteNotificationsService siteNotificationsService) {
        this.siteNotificationsService = siteNotificationsService;
    }

    /**
     * 异步发送通知。
     *
     * @param message 通知发送消息
     */
    @Async
    public void dispatchAsync(NotificationDispatchMessage message) {
        if (message == null || message.receiverIds() == null || message.receiverIds().isEmpty()) {
            return;
        }
        for (String userId : message.receiverIds()) {
            dispatchToUser(message, userId);
        }
    }

    /**
     * 向单个用户发送通知，失败重试 3 次。
     *
     * @param message 通知发送消息
     * @param userId  接收人用户 ID
     */
    private void dispatchToUser(NotificationDispatchMessage message, String userId) {
        boolean success = false;
        for (int attempt = 1; attempt <= MAX_RETRY + 1; attempt++) {
            try {
                SiteNotifications notification = SiteNotifications.builder()
                        .userId(userId)
                        .type(message.type())
                        .title(message.title())
                        .content(message.content())
                        .isRead(0)
                        .createTime(LocalDateTime.now(TimeConstants.ZONE))
                        .build();
                if (siteNotificationsService.save(notification)) {
                    success = true;
                    break;
                }
                log.warn("通知写入返回 false eventId={}, userId={}, attempt={}/{}",
                        message.eventId(), userId, attempt, MAX_RETRY + 1);
            } catch (RuntimeException ex) {
                log.warn("通知写入异常 eventId={}, userId={}, attempt={}/{}",
                        message.eventId(), userId, attempt, MAX_RETRY + 1, ex);
            }
            if (attempt <= MAX_RETRY && !sleepQuietly()) {
                log.error("通知重试被中断 eventId={}, userId={}", message.eventId(), userId);
                break;
            }
        }
        if (!success) {
            log.error("NOTIFICATION_ALERT eventId={}, userId={}, type={}, retry={} 通知发送失败，已重试 {} 次后升级告警",
                    message.eventId(), userId, message.type(), MAX_RETRY, MAX_RETRY);
        }
    }

    /**
     * 静默等待重试间隔；线程被中断时恢复中断标记。
     *
     * @return 正常等待完成返回 true，被中断返回 false
     */
    private boolean sleepQuietly() {
        try {
            Thread.sleep(RETRY_DELAY_MS);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
