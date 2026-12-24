package com.openjiuwen.iam.controller;

import com.openjiuwen.iam.context.AuthContext;
import com.openjiuwen.iam.context.AuthContextHolder;
import com.openjiuwen.iam.dto.AdminUserResponse;
import com.openjiuwen.iam.dto.AdminUserRoleUpdateRequest;
import com.openjiuwen.iam.dto.AdminUserStatusUpdateRequest;
import com.openjiuwen.iam.service.AdminUserService;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.UserRole;
import com.openjiuwen.common.enums.UserStatus;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理入口与用户管理接口。
 *
 * <p>管理入口与用户列表仅系统管理员可访问；登录认证由 AuthFilter 统一处理，
 * 权限码由 AuthInterceptor 校验，未登录返回 401，越权返回 403。
 */
@RestController
@RequestMapping("/admin")
@Validated
public class AdminController {

    private final AdminUserService adminUserService;

    /**
     * 构造管理端 Controller。
     *
     * @param adminUserService 管理端用户查询服务
     */
    public AdminController(AdminUserService adminUserService) {
        this.adminUserService = adminUserService;
    }

    /**
     * 管理入口鉴权。
     *
     * <p>系统管理、审核流程配置与用户管理入口仅系统管理员可见；前端可先调用本接口，
     * 200 展示管理入口，403 不展示。接口同时要求用户、系统配置、审核流程配置三项管理权限。
     *
     * @return 鉴权通过固定返回 true
     */
    @RequirePermission({RolePermissions.USER_MANAGE, RolePermissions.SYSTEM_CONFIG,
            RolePermissions.REVIEW_FLOW_MANAGE})
    @GetMapping("/entry")
    public Result<Boolean> entry() {
        return Result.success(Boolean.TRUE);
    }

    /**
     * 用户分页查询。
     *
     * @param keyword  关键词，匹配登录名 / 显示名 / 邮箱
     * @param role     角色筛选
     * @param status   状态筛选
     * @param pageNum  页码，从 1 开始
     * @param pageSize 每页条数
     * @return 用户分页结果
     */
    @RequirePermission(RolePermissions.USER_MANAGE)
    @GetMapping("/users")
    public Result<PageResult<AdminUserResponse>> users(
            @RequestParam(value = "keyword", required = false)
            @Size(max = 255, message = "keyword 长度不能超过 255") String keyword,
            @RequestParam(value = "role", required = false) UserRole role,
            @RequestParam(value = "status", required = false) UserStatus status,
            @RequestParam(value = "pageNum", required = false) Long pageNum,
            @RequestParam(value = "pageSize", required = false) Long pageSize) {
        return Result.success(adminUserService.pageUsers(keyword, role, status, pageNum, pageSize));
    }

    /**
     * 调整用户角色。
     *
     * <p>仅支持 USER / REVIEWER / SYSTEM_ADMIN 单角色；不能移除最后一个超级管理员，
     * 也不能降低自己的超级管理员角色。成功后写审计并清理认证缓存。
     *
     * @param body    角色变更请求
     * @param request HTTP 请求
     * @return 更新后的用户信息
     */
    @RequirePermission(RolePermissions.USER_MANAGE)
    @PostMapping("/users/role")
    public Result<AdminUserResponse> updateRole(@Valid @RequestBody AdminUserRoleUpdateRequest body,
                                                HttpServletRequest request) {
        AuthContext operator = AuthContextHolder.require(request);
        return Result.success(adminUserService.updateRole(body.getUserId(), body.getRole(), operator));
    }

    /**
     * 停用或启用用户。
     *
     * <p>停用时删除该用户全部登录令牌并清理认证缓存，使其请求立即失效；启用后用户可重新登录。
     * 不能停用自己的账号。
     *
     * @param body    状态变更请求
     * @param request HTTP 请求
     * @return 更新后的用户信息
     */
    @RequirePermission(RolePermissions.USER_MANAGE)
    @PostMapping("/users/status")
    public Result<AdminUserResponse> updateStatus(@Valid @RequestBody AdminUserStatusUpdateRequest body,
                                                  HttpServletRequest request) {
        AuthContext operator = AuthContextHolder.require(request);
        return Result.success(adminUserService.updateStatus(body.getUserId(), body.getStatus(), operator));
    }
}
