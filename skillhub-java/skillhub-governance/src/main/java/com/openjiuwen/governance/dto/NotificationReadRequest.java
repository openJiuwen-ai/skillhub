package com.openjiuwen.governance.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 当前账户的通知已读请求，单条与全部两种范围互斥。 */
public record NotificationReadRequest(
        @Size(max = 50, message = "notificationId 长度不能超过 50")
        @Pattern(regexp = "\\S+", message = "notificationId 不能为空或包含空白字符")
        String notificationId,
        Boolean isAll) {
}
