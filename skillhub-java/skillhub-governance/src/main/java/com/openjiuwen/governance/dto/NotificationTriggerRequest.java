package com.openjiuwen.governance.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.openjiuwen.governance.enums.NotificationEventType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 通知事件触发请求。
 *
 * <p>一个事件可通知多个接收人；同一事件内重复的接收人会先去重。{@code eventId} 用于跨请求按
 * “业务事件 + 接收人”去重，未传时由服务端生成。
 */
@Data
public class NotificationTriggerRequest {

    /** 业务事件 ID；建议传入，未传时服务端生成 */
    @Size(max = 64, message = "eventId 长度不能超过 64")
    @Pattern(regexp = "^[A-Za-z0-9_-]*$", message = "eventId 仅支持字母、数字、下划线和短横线")
    @JsonAlias({"id", "event_id"})
    private String eventId;

    /** 事件类型：review / group / grant / system */
    @NotNull(message = "eventType 不能为空")
    @JsonAlias({"type", "event_type"})
    private NotificationEventType eventType;

    /** 接收人用户 ID 列表 */
    @NotEmpty(message = "receiverIds 不能为空")
    @Size(max = 1000, message = "receiverIds 数量不能超过 1000")
    @JsonAlias({"receivers", "userIds", "users", "receiver_ids"})
    private List<@NotBlank(message = "receiverId 不能为空")
            @Size(max = 50, message = "receiverId 长度不能超过 50") String> receiverIds;

    /** 通知标题 */
    @NotBlank(message = "title 不能为空")
    @Size(max = 255, message = "title 长度不能超过 255")
    private String title;

    /** 通知正文，可为空 */
    @Size(max = 4096, message = "content 长度不能超过 4096")
    @JsonAlias("message")
    private String content;
}
