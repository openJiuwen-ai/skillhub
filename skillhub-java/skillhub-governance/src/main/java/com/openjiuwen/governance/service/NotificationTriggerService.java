package com.openjiuwen.governance.service;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.redis.RedisKeyConstants;
import com.openjiuwen.governance.dto.NotificationTriggerRequest;
import com.openjiuwen.governance.dto.NotificationTriggerResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 通知事件触发服务。
 *
 * <p>负责校验事件、按业务事件 + 接收人（Redis，7 天）去重，并把新接收人交给异步发送器；
 * 异步发送失败由 {@link NotificationDispatcher} 重试，不影响本方法返回。
 */
@Service
public class NotificationTriggerService {

    private static final Logger log = LoggerFactory.getLogger(NotificationTriggerService.class);

    /** 事件 + 接收人去重有效期 */
    private static final Duration DEDUP_TTL = Duration.ofDays(7);

    /** 事件 ID 合法格式 */
    private static final String EVENT_ID_PATTERN = "^[A-Za-z0-9_-]{1,64}$";

    private final RedisClient redisClient;

    private final NotificationDispatcher notificationDispatcher;

    /**
     * 构造通知事件触发服务。
     *
     * @param redisClient            Redis 客户端
     * @param notificationDispatcher 异步通知发送器
     */
    public NotificationTriggerService(RedisClient redisClient, NotificationDispatcher notificationDispatcher) {
        this.redisClient = redisClient;
        this.notificationDispatcher = notificationDispatcher;
    }

    /**
     * 触发通知事件。
     *
     * @param request 通知事件请求
     * @return 事件接收结果（去重计数）
     */
    public NotificationTriggerResponse trigger(NotificationTriggerRequest request) {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
        }
        if (request.getEventType() == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "eventType 不能为空");
        }
        String eventId = normalizeEventId(request.getEventId());
        String title = normalizeTitle(request.getTitle());
        String content = normalizeContent(request.getContent());
        Set<String> receiverIds = normalizeReceiverIds(request.getReceiverIds());

        List<String> acceptedReceivers = new ArrayList<>();
        for (String receiverId : receiverIds) {
            if (markEventReceiver(eventId, receiverId)) {
                acceptedReceivers.add(receiverId);
            }
        }
        int deduplicatedCount = receiverIds.size() - acceptedReceivers.size();

        if (!acceptedReceivers.isEmpty()) {
            NotificationDispatchMessage message = new NotificationDispatchMessage(
                    eventId,
                    request.getEventType().getNotificationType().getCode(),
                    List.copyOf(acceptedReceivers),
                    title,
                    content);
            try {
                notificationDispatcher.dispatchAsync(message);
            } catch (RuntimeException ex) {
                // 异步投递失败不影响触发方主业务；发送器内部还会按接收人重试写入
                log.error("通知事件异步投递失败 eventId={}, receiverCount={}",
                        eventId, acceptedReceivers.size(), ex);
            }
        }
        return NotificationTriggerResponse.builder()
                .eventId(eventId)
                .eventType(request.getEventType())
                .accepted(true)
                .receiverCount(receiverIds.size())
                .acceptedCount(acceptedReceivers.size())
                .deduplicatedCount(deduplicatedCount)
                .build();
    }

    /**
     * 规范化事件 ID；未传时生成 32 位十六进制事件 ID。
     *
     * @param rawEventId 原始事件 ID
     * @return 合法事件 ID
     */
    private String normalizeEventId(String rawEventId) {
        if (!StringUtils.hasText(rawEventId)) {
            return UUID.randomUUID().toString().replace("-", "");
        }
        String eventId = rawEventId.trim();
        if (!eventId.matches(EVENT_ID_PATTERN)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "eventId 仅支持字母、数字、下划线和短横线，长度 1-64");
        }
        return eventId;
    }

    /**
     * 规范化通知标题。
     *
     * @param rawTitle 原始标题
     * @return 去除首尾空白后的标题
     */
    private String normalizeTitle(String rawTitle) {
        if (!StringUtils.hasText(rawTitle)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "title 不能为空");
        }
        String title = rawTitle.trim();
        if (title.length() > 255) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "title 长度不能超过 255");
        }
        return title;
    }

    /**
     * 规范化通知正文。
     *
     * @param rawContent 原始正文
     * @return 去除首尾空白后的正文；空白字符串转为 null
     */
    private String normalizeContent(String rawContent) {
        if (rawContent == null) {
            return null;
        }
        String content = rawContent.trim();
        if (content.length() > 4096) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "content 长度不能超过 4096");
        }
        return content.isEmpty() ? null : content;
    }

    /**
     * 规范化并去重接收人。
     *
     * @param rawReceiverIds 原始接收人列表
     * @return 去重后的接收人集合
     */
    private Set<String> normalizeReceiverIds(List<String> rawReceiverIds) {
        if (rawReceiverIds == null || rawReceiverIds.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "receiverIds 不能为空");
        }
        Set<String> receiverIds = new LinkedHashSet<>();
        for (String rawReceiverId : rawReceiverIds) {
            if (!StringUtils.hasText(rawReceiverId)) {
                continue;
            }
            String receiverId = rawReceiverId.trim();
            if (receiverId.length() > 50) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "receiverId 长度不能超过 50");
            }
            receiverIds.add(receiverId);
        }
        if (receiverIds.isEmpty()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "receiverIds 不能为空");
        }
        return receiverIds;
    }

    /**
     * 为业务事件 + 接收人打去重标记。
     *
     * <p>Redis 不可用时放行发送，保证通知链路不因去重失败而阻断；去重失败只记录告警日志。
     *
     * @param eventId    事件 ID
     * @param receiverId 接收人用户 ID
     * @return 首次处理返回 true，已处理返回 false
     */
    private boolean markEventReceiver(String eventId, String receiverId) {
        try {
            String dedupKey = RedisKeyConstants.GOVERNANCE_NOTIFICATION_DEDUP_PREFIX
                    + eventId + ":" + receiverId;
            return redisClient.setIfAbsent(dedupKey, "1", DEDUP_TTL);
        } catch (RuntimeException ex) {
            log.warn("通知事件去重标记失败，按首次处理继续 eventId={}, receiverId={}", eventId, receiverId, ex);
            return true;
        }
    }
}
