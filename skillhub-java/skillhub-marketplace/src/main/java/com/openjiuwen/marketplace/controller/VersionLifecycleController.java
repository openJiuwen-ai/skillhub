package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.lifecycle.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 登录用户的版本下架/恢复入口，作者及系统管理员权限由业务边界按真实身份复核。 */
@RestController
@RequestMapping("/assets/version")
@RequiredArgsConstructor
public class VersionLifecycleController {
    private final ArtifactPrincipalResolver principals;
    private final VersionLifecycleService lifecycle;

    /**
     * 下架或恢复单个版本，published请求映射为success；不会删除对象、修改审核状态或资产生命周期。
     * @param request 目标版本及offline/published动作
     * @param httpRequest 用于解析Authorization中的站内用户令牌
     * @param response 设置禁止缓存响应头
     * @return 状态、有效版本及是否真正变更
     */
    @PostMapping(value = "/lifecycle", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result<VersionLifecycleResponse> change(@Valid @RequestBody VersionLifecycleRequest request,
            HttpServletRequest httpRequest, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(httpRequest.getHeader(HttpHeaders.AUTHORIZATION));
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        return Result.success(lifecycle.change(principal, request));
    }
}
