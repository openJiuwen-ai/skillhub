package com.openjiuwen.iam.dto;

import com.openjiuwen.common.enums.UserRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 管理端用户角色变更请求。
 */
@Data
public class AdminUserRoleUpdateRequest {

    /** 目标用户 ID */
    @NotBlank(message = "userId 不能为空")
    @Size(max = 50, message = "userId 长度不能超过 50")
    private String userId;

    /** 目标角色：USER / REVIEWER / SYSTEM_ADMIN */
    @NotNull(message = "role 不能为空")
    private UserRole role;
}
