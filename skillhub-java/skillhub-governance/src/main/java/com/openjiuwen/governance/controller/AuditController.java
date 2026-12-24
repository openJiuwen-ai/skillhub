package com.openjiuwen.governance.controller;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.governance.dto.AuditLogDetailResponse;
import com.openjiuwen.governance.dto.AuditLogListItemResponse;
import com.openjiuwen.governance.dto.AuditLogQueryRequest;
import com.openjiuwen.governance.service.AuditQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端审计日志查询接口。
 *
 * <p>仅具备 {@code audit.view} 权限的审核员/系统管理员可访问；列表支持对象、操作、状态、
 * 操作人、来源、关键词、时间范围筛选与分页，详情返回完整审计记录。
 */
@RestController
@RequestMapping("/audit")
@RequirePermission(RolePermissions.AUDIT_VIEW)
public class AuditController {

    private final AuditQueryService auditQueryService;

    /**
     * 构造审计 Controller。
     *
     * @param auditQueryService 审计查询服务
     */
    public AuditController(AuditQueryService auditQueryService) {
        this.auditQueryService = auditQueryService;
    }

    /**
     * 分页查询审计日志。
     *
     * @param query 查询参数
     * @return 审计日志分页结果
     */
    @GetMapping("/logs")
    public Result<PageResult<AuditLogListItemResponse>> list(@ModelAttribute AuditLogQueryRequest query) {
        return Result.success(auditQueryService.list(query));
    }

    /**
     * 查询审计日志详情。
     *
     * @param auditId 审计日志 ID
     * @return 审计详情
     */
    @GetMapping("/logs/{id}")
    public Result<AuditLogDetailResponse> detail(@PathVariable("id") String auditId) {
        return Result.success(auditQueryService.detail(auditId));
    }
}
