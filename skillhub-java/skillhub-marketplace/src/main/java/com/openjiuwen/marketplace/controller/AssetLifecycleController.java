package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.lifecycle.AssetLifecycleRequest;
import com.openjiuwen.marketplace.lifecycle.AssetLifecycleResponse;
import com.openjiuwen.marketplace.lifecycle.AssetLifecycleService;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 登录用户的整体资产下架、恢复、废弃入口，作者及管理员权限由业务边界复核。 */
@RestController
@RequestMapping("/assets")
@RequiredArgsConstructor
public class AssetLifecycleController {
    private final ArtifactPrincipalResolver principals;
    private final AssetLifecycleService lifecycle;

    /**
     * 校验登录身份并变更资产状态，不修改版本审核或发布结果。
     * @param request 资产ID及目标状态
     * @param httpRequest 用于解析Authorization中的站内用户令牌
     * @param response 设置禁止缓存响应头
     * @return 资产状态、有效版本及是否实际变更
     */
    @PostMapping(value = "/lifecycle", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result<AssetLifecycleResponse> change(@Valid @RequestBody AssetLifecycleRequest request,
                                                HttpServletRequest httpRequest, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(httpRequest.getHeader(HttpHeaders.AUTHORIZATION));
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        return Result.success(lifecycle.change(principal, request));
    }
}
