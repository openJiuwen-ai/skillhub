package com.openjiuwen.iam.dto;

import com.openjiuwen.common.enums.UserStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 管理端用户停用/启用请求。
 */
@Data
public class AdminUserStatusUpdateRequest {

    /** 目标用户 ID */
    @NotBlank(message = "userId 不能为空")
    @Size(max = 50, message = "userId 长度不能超过 50")
    private String userId;

    /** 目标状态：active / disabled */
    @NotNull(message = "status 不能为空")
    private UserStatus status;
}
