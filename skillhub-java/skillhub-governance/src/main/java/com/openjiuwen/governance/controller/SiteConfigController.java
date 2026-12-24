package com.openjiuwen.governance.controller;

import com.openjiuwen.common.result.Result;
import com.openjiuwen.governance.dto.SiteConfigResponse;
import com.openjiuwen.governance.service.SiteConfigQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开站点配置查询接口。
 *
 * <p>返回功能开关、登录方式、推荐 TopK、RRF k/BM25 权重等非敏感配置；前端在登录前即可读取，
 * 用于控制入口显示/隐藏与运行时参数。
 */
@RestController
@RequestMapping("/site")
public class SiteConfigController {

    private final SiteConfigQueryService siteConfigQueryService;

    /**
     * 构造站点配置 Controller。
     *
     * @param siteConfigQueryService 站点配置查询服务
     */
    public SiteConfigController(SiteConfigQueryService siteConfigQueryService) {
        this.siteConfigQueryService = siteConfigQueryService;
    }

    /**
     * 查询公开站点配置。
     *
     * @return 非敏感站点配置
     */
    @GetMapping("/config")
    public Result<SiteConfigResponse> config() {
        return Result.success(siteConfigQueryService.getPublicConfig());
    }
}
