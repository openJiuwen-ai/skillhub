package com.openjiuwen.governance.controller;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.governance.dto.SiteConfigResponse;
import com.openjiuwen.governance.dto.SiteConfigUpdateRequest;
import com.openjiuwen.governance.service.SiteConfigQueryService;
import com.openjiuwen.governance.service.SiteConfigSaveService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端站点配置保存接口。
 *
 * <p>要求 system.config 权限；校验配置键和值后写入并刷新公开配置缓存，同时写审计。
 */
@RestController
@RequestMapping("/admin/site")
public class AdminSiteConfigController {

    private final SiteConfigSaveService siteConfigSaveService;

    private final SiteConfigQueryService siteConfigQueryService;

    /**
     * 构造管理端站点配置 Controller。
     *
     * @param siteConfigSaveService  站点配置保存服务
     * @param siteConfigQueryService 站点配置查询服务
     */
    public AdminSiteConfigController(SiteConfigSaveService siteConfigSaveService,
                                     SiteConfigQueryService siteConfigQueryService) {
        this.siteConfigSaveService = siteConfigSaveService;
        this.siteConfigQueryService = siteConfigQueryService;
    }

    /**
     * 保存单个站点配置项。
     *
     * @param body    保存请求
     * @param request HTTP 请求
     * @return 保存后的公开站点配置
     */
    @RequirePermission(RolePermissions.SYSTEM_CONFIG)
    @PostMapping("/config")
    public Result<SiteConfigResponse> saveConfig(@Valid @RequestBody SiteConfigUpdateRequest body,
                                                 HttpServletRequest request) {
        AccessPrincipal operator = AccessPrincipalHolder.require(request);
        siteConfigSaveService.saveConfig(body, operator);
        // 保存事务已提交，重新读取公开配置并刷新缓存
        return Result.success(siteConfigQueryService.getPublicConfig());
    }
}
