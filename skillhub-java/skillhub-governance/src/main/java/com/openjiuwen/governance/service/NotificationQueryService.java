package com.openjiuwen.governance.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.enums.NotificationType;
import com.openjiuwen.common.enums.StringCodeEnums;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.governance.dto.NotificationListItemResponse;
import com.openjiuwen.governance.dto.NotificationUnreadCountResponse;
import com.openjiuwen.governance.entity.SiteNotifications;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 站内通知查询与已读服务。
 *
 * <p>所有查询都以当前登录用户 ID 为强制条件，不接受外部传入的用户 ID；支持全部/未读筛选、
 * 通知类型筛选与分页。未读计数单独提供，供通知中心铃铛轮询。
 */
@Service
public class NotificationQueryService {

    private final SiteNotificationsService siteNotificationsService;

    /**
     * 构造站内通知查询服务。
     *
     * @param siteNotificationsService 站内通知表级服务
     */
    public NotificationQueryService(SiteNotificationsService siteNotificationsService) {
        this.siteNotificationsService = siteNotificationsService;
    }

    /**
     * 分页查询当前用户的通知。
     *
     * @param unread   是否仅看未读；true 仅未读，false 或为空不限制
     * @param status   兼容状态筛选：all / unread / read；优先级低于 unread
     * @param filter   兼容筛选：all / unread / read；优先级低于 status
     * @param isRead   兼容已读筛选：0 未读 / 1 已读；优先级低于 status/filter
     * @param type     通知类型：review / group / system；为空不筛选
     * @param pageNum  页码
     * @param pageSize 每页条数
     * @param principal 当前登录主体
     * @return 通知分页结果
     */
    public PageResult<NotificationListItemResponse> listNotifications(Boolean unread, String status, String filter,
                                                                      Integer isRead, String type, Long pageNum,
                                                                      Long pageSize, AccessPrincipal principal) {
        String userId = requireUserId(principal);
        Boolean unreadFilter = resolveUnreadFilter(unread, status, filter, isRead);
        NotificationType notificationType = resolveNotificationType(type);
        long normalizedPageNum = PaginationConstants.normalizePageNum(pageNum);
        long normalizedPageSize = PaginationConstants.normalizePageSize(pageSize);

        LambdaQueryWrapper<SiteNotifications> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(SiteNotifications::getUserId, userId);
        if (Boolean.TRUE.equals(unreadFilter)) {
            wrapper.eq(SiteNotifications::getIsRead, 0);
        } else if (Boolean.FALSE.equals(unreadFilter)) {
            wrapper.eq(SiteNotifications::getIsRead, 1);
        }
        if (notificationType != null) {
            wrapper.eq(SiteNotifications::getType, notificationType.getCode());
        }
        wrapper.orderByDesc(SiteNotifications::getCreateTime)
                .orderByDesc(SiteNotifications::getNotificationId);

        Page<SiteNotifications> page = new Page<>(normalizedPageNum, normalizedPageSize);
        Page<SiteNotifications> result = siteNotificationsService.page(page, wrapper);
        if (result == null) {
            return PageResult.empty(normalizedPageNum, normalizedPageSize);
        }
        List<SiteNotifications> notifications = result.getRecords();
        List<NotificationListItemResponse> records = notifications == null || notifications.isEmpty()
                ? Collections.emptyList()
                : notifications.stream().map(this::toResponse).toList();
        return PageResult.of(records, result.getTotal(), normalizedPageNum, normalizedPageSize);
    }

    /**
     * 只更新当前账户的未读通知，保留已经记录的阅读时间。
     *
     * @param notificationId 单条通知 ID
     * @param isAll 是否标记当前账户的全部未读通知
     * @param principal 当前登录主体
     */
    public void markRead(String notificationId, Boolean isAll, AccessPrincipal principal) {
        String userId = requireUserId(principal);
        boolean all = Boolean.TRUE.equals(isAll);
        if ((all && notificationId != null) || (!all && !StringUtils.hasText(notificationId))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请提供 notificationId 或 isAll=true，两者不能同时指定");
        }

        siteNotificationsService.update(new LambdaUpdateWrapper<SiteNotifications>()
                .eq(SiteNotifications::getUserId, userId)
                .eq(SiteNotifications::getIsRead, 0)
                .eq(!all, SiteNotifications::getNotificationId, notificationId)
                .set(SiteNotifications::getIsRead, 1)
                .set(SiteNotifications::getReadAt, LocalDateTime.now(TimeConstants.ZONE)));
    }

    /**
     * 查询当前用户未读通知数量。
     *
     * @param principal 当前登录主体
     * @return 未读计数
     */
    public NotificationUnreadCountResponse countUnread(AccessPrincipal principal) {
        String userId = requireUserId(principal);
        long unreadCount = siteNotificationsService.count(new LambdaQueryWrapper<SiteNotifications>()
                .eq(SiteNotifications::getUserId, userId)
                .eq(SiteNotifications::getIsRead, 0));
        return NotificationUnreadCountResponse.builder().unreadCount(unreadCount).build();
    }

    /**
     * 解析未读筛选条件。
     *
     * <p>返回 true 表示仅未读、false 表示仅已读、null 表示全部。unread 优先；其次 status、filter；
     * 最后 isRead。unread=false 按“不限制未读”处理即全部。
     *
     * @param unread 未读布尔筛选
     * @param status 状态别名
     * @param filter 筛选别名
     * @param isRead 已读整数筛选
     * @return 未读筛选三态值
     */
    private Boolean resolveUnreadFilter(Boolean unread, String status, String filter, Integer isRead) {
        if (unread != null) {
            return unread ? Boolean.TRUE : null;
        }
        String normalized = StringUtils.hasText(status) ? status.trim().toLowerCase(Locale.ROOT)
                : (StringUtils.hasText(filter) ? filter.trim().toLowerCase(Locale.ROOT) : null);
        if (StringUtils.hasText(normalized)) {
            return switch (normalized) {
                case "unread", "0" -> Boolean.TRUE;
                case "all" -> null;
                case "read", "1" -> Boolean.FALSE;
                default -> throw new BizException(CommonErrorCode.PARAM_INVALID,
                        "status/filter 仅支持 all、unread 或 read");
            };
        }
        if (isRead != null) {
            if (isRead == 0) {
                return Boolean.TRUE;
            }
            if (isRead == 1) {
                return Boolean.FALSE;
            }
            throw new BizException(CommonErrorCode.PARAM_INVALID, "isRead 仅支持 0 或 1");
        }
        return null;
    }

    /**
     * 解析通知类型筛选。
     *
     * @param type 通知类型编码
     * @return 通知类型；为空返回 null
     */
    private NotificationType resolveNotificationType(String type) {
        if (!StringUtils.hasText(type)) {
            return null;
        }
        NotificationType notificationType = StringCodeEnums.fromCodeOrNull(
                NotificationType.class, type.trim().toLowerCase(Locale.ROOT));
        if (notificationType == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "type 仅支持 review、group 或 system");
        }
        return notificationType;
    }

    /**
     * 获取当前登录用户 ID；群组访问密钥等非用户凭据拒绝访问用户通知。
     *
     * @param principal 当前登录主体
     * @return 用户 ID
     */
    private String requireUserId(AccessPrincipal principal) {
        if (principal == null) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        if (!principal.isUser() || !StringUtils.hasText(principal.getUserId())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前凭据不支持访问用户通知");
        }
        return principal.getUserId();
    }

    /**
     * 通知实体转列表响应。
     *
     * @param notification 通知实体
     * @return 列表项
     */
    private NotificationListItemResponse toResponse(SiteNotifications notification) {
        return NotificationListItemResponse.builder()
                .notificationId(notification.getNotificationId())
                .userId(notification.getUserId())
                .type(notification.getType())
                .title(notification.getTitle())
                .content(notification.getContent())
                .isRead(notification.getIsRead())
                .readAt(notification.getReadAt())
                .createTime(notification.getCreateTime())
                .build();
    }
}
