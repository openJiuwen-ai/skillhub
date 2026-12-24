package com.openjiuwen.governance.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 站点配置保存请求。
 *
 * <p>单次保存一个公开配置项；{@code configValue} 按配置项类型校验后统一以 JSON 文本落库。
 */
@Data
public class SiteConfigUpdateRequest {

    /** 配置键，只允许公开白名单中的可写项 */
    @NotBlank(message = "configKey 不能为空")
    @Size(max = 50, message = "configKey 长度不能超过 50")
    @JsonAlias({"key"})
    private String configKey;

    /** 配置值，布尔/整数/浮点数按配置项校验 */
    @NotNull(message = "configValue 不能为空")
    @JsonAlias({"value"})
    private JsonNode configValue;
}
