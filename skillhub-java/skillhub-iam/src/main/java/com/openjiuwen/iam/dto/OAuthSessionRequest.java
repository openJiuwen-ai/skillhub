package com.openjiuwen.iam.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * OAuth 会话换取请求。
 *
 * <p>使用 POST + JSON body 传递一次性 oauth_session，避免 session 出现在 GET query、反向代理日志与 Referer 中。
 */
@Data
public class OAuthSessionRequest {

    /** 回调重定向带回的一次性会话 id */
    @NotBlank(message = "session 不能为空")
    @Size(min = 8, max = 256, message = "session 长度须在 8-256 之间")
    private String session;
}
