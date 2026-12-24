package com.openjiuwen.distribution.controller;

import com.openjiuwen.distribution.search.index.*;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

/** 设计7章管理员索引重建入口；/api/v1前缀由公共MVC配置添加，不开放匿名维护接口。 */
@RestController
@RequestMapping("/admin/search")
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"skillhub.search.enabled", "skillhub.storage.enabled"}, havingValue = "true")
public class SearchIndexController {
    private final ArtifactPrincipalResolver principals;
    private final SystemPermissionEvaluator permissions;
    private final AssetIndexBuildService builds;
    /** 系统管理员同步执行全量或指定资产增量；正文不含任意对象Key、用户ID、角色或向量。 */
    @PostMapping("/rebuild")
    public Result<IndexBuildResult> rebuild(@Valid @RequestBody RebuildIndexRequest body,
                                            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        permissions.require(principal, RolePermissions.SYSTEM_CONFIG);
        return Result.success(builds.rebuild(body));
    }
}
