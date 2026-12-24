package com.openjiuwen.governance.controller;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.governance.dto.SearchIndexRebuildRequest;
import com.openjiuwen.governance.dto.SearchIndexRebuildResponse;
import com.openjiuwen.governance.service.SearchIndexRebuildService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端检索索引重建接口。
 *
 * <p>仅系统管理员（system.config）可调用；支持增量/全量重建，使用 ShedLock 防并发，
 * 任务 ID 为 {@code index-rebuild}，最近一次执行状态可在定时任务状态接口查询。
 * 方法路径使用 /reindex，避免与检索模块的 /rebuild 接口路径冲突。
 */
@RestController
@RequestMapping("/admin/search")
public class AdminSearchController {

    private final SearchIndexRebuildService searchIndexRebuildService;

    /**
     * 构造检索索引重建 Controller。
     *
     * @param searchIndexRebuildService 检索索引重建服务
     */
    public AdminSearchController(SearchIndexRebuildService searchIndexRebuildService) {
        this.searchIndexRebuildService = searchIndexRebuildService;
    }

    /**
     * 触发检索索引重建。
     *
     * <p>请求体 {@code {mode}} 或查询参数 {@code mode} 指定 incremental / full，默认 full；
     * 同时传时以请求体为准。重建动作通过 Spring 事件交给 asset-public 检索索引模块执行。
     *
     * @param mode    查询参数兼容模式
     * @param body    请求体
     * @param request HTTP 请求
     * @return 触发结果与任务最近一次状态
     */
    /*@RequirePermission(RolePermissions.SYSTEM_CONFIG)
    @PostMapping("/reindex")
    public Result<SearchIndexRebuildResponse> rebuild(
            @RequestParam(value = "mode", required = false) String mode,
            @Valid @RequestBody(required = false) SearchIndexRebuildRequest body,
            HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        String requestedMode = body != null && StringUtils.hasText(body.getMode()) ? body.getMode() : mode;
        return Result.success(searchIndexRebuildService.rebuild(requestedMode, principal));
    }*/
}
