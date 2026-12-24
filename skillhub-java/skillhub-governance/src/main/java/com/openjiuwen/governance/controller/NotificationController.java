package com.openjiuwen.governance.controller;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.governance.dto.NotificationTriggerRequest;
import com.openjiuwen.governance.dto.NotificationTriggerResponse;
import com.openjiuwen.governance.service.NotificationTriggerService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知事件触发接口。
 *
 * <p>用于审核、群组、授权、系统事件触发站内通知；事件经过去重后异步发送，
 * 通知写入失败由异步发送器重试，不会反向影响调用方的业务结果。
 */
@RestController
@RequestMapping("/notifications")
public class NotificationController {

    private final NotificationTriggerService notificationTriggerService;

    /**
     * 构造通知 Controller。
     *
     * @param notificationTriggerService 通知事件触发服务
     */
    public NotificationController(NotificationTriggerService notificationTriggerService) {
        this.notificationTriggerService = notificationTriggerService;
    }

    /**
     * 触发通知事件。
     *
     * @param request 通知事件请求
     * @return 事件接收与去重结果
     */
    @RequirePermission(RolePermissions.SYSTEM_CONFIG)
    @PostMapping("/trigger")
    public Result<NotificationTriggerResponse> trigger(@Valid @RequestBody NotificationTriggerRequest request) {
        return Result.success(notificationTriggerService.trigger(request));
    }
}
