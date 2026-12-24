package com.openjiuwen.distribution.controller;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import com.openjiuwen.distribution.download.DownloadEventItem;
import com.openjiuwen.distribution.download.DownloadEventQuery;
import com.openjiuwen.distribution.service.DownloadEventsService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 全站下载流水分页入口；复用统一身份及stats.view权限，公共MVC添加/api/v1前缀。 */
@RestController
@RequestMapping("/downloads")
@RequiredArgsConstructor
public class DownloadEventsController {
    /** 统一解析用户令牌，不接收请求参数中的身份或角色。 */
    private final ArtifactPrincipalResolver principals;
    /** 按当前数据库角色校验统计查看权限。 */
    private final SystemPermissionEvaluator permissions;
    /** 下载流水归属模块的表级服务，接口查询不依赖MinIO或检索服务。 */
    private final DownloadEventsService downloads;

    /** 登录并获准后读取流水分页；data.total为当前保留的全部下载请求记录数。 */
    @GetMapping
    public Result<PageResult<DownloadEventItem>> list(@ModelAttribute DownloadEventQuery query,
            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        permissions.require(principal, RolePermissions.STATS_VIEW);
        return Result.success(downloads.queryPage(query));
    }
}
