package com.openjiuwen.governance.controller;

import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequireLogin;
import com.openjiuwen.governance.dto.NotificationListItemResponse;
import com.openjiuwen.governance.dto.NotificationReadRequest;
import com.openjiuwen.governance.dto.NotificationUnreadCountResponse;
import com.openjiuwen.governance.service.NotificationQueryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知中心查询与已读接口。
 *
 * <p>仅登录用户可访问；服务端强制按当前登录用户查询。通知列表支持全部/未读筛选与分页，
 * 未读计数供通知中心铃铛轮询。群组访问密钥无用户身份，访问时返回 403。
 */
@RestController
@RequestMapping("/notifications")
@RequireLogin
public class NotificationQueryController {

    private final NotificationQueryService notificationQueryService;

    /**
     * 构造通知查询 Controller。
     *
     * @param notificationQueryService 通知查询服务
     */
    public NotificationQueryController(NotificationQueryService notificationQueryService) {
        this.notificationQueryService = notificationQueryService;
    }

    /**
     * 查询当前用户的通知列表。
     *
     * @param unread        是否仅看未读
     * @param status        状态兼容参数：all / unread / read
     * @param filter        筛选兼容参数：all / unread / read
     * @param isRead        已读兼容参数：0 未读 / 1 已读
     * @param isReadSnake   已读兼容参数别名
     * @param type          通知类型：review / group / system
     * @param pageNum       页码
     * @param pageSize      每页条数
     * @param page          页码别名
     * @param pageSizeSnake 每页条数别名
     * @param request       HTTP 请求
     * @return 通知分页结果
     */
    @GetMapping
    public Result<PageResult<NotificationListItemResponse>> list(
            @RequestParam(value = "unread", required = false) Boolean unread,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "filter", required = false) String filter,
            @RequestParam(value = "isRead", required = false) Integer isRead,
            @RequestParam(value = "is_read", required = false) Integer isReadSnake,
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "pageNum", required = false) Long pageNum,
            @RequestParam(value = "pageSize", required = false) Long pageSize,
            @RequestParam(value = "page", required = false) Long page,
            @RequestParam(value = "page_size", required = false) Long pageSizeSnake,
            HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        Long effectivePageNum = pageNum != null ? pageNum : page;
        Long effectivePageSize = pageSize != null ? pageSize : pageSizeSnake;
        Integer effectiveIsRead = isRead != null ? isRead : isReadSnake;
        return Result.success(notificationQueryService.listNotifications(unread, status, filter, effectiveIsRead,
                type, effectivePageNum, effectivePageSize, principal));
    }

    /**
     * 标记当前用户的单条通知或全部未读通知。
     *
     * @param body 已读范围
     * @param request HTTP 请求
     * @return 操作结果
     */
    @PostMapping("/read")
    public Result<Void> markRead(@Valid @RequestBody NotificationReadRequest body, HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        notificationQueryService.markRead(body.notificationId(), body.isAll(), principal);
        return Result.success();
    }

    /**
     * 查询当前用户未读通知数量。
     *
     * @param request HTTP 请求
     * @return 未读计数
     */
    @GetMapping("/unread-count")
    public Result<NotificationUnreadCountResponse> unreadCount(HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(notificationQueryService.countUnread(principal));
    }
}
