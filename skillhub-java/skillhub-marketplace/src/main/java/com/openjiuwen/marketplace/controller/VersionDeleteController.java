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
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 登录用户的版本删除入口；作者及管理员权限由业务边界复核，对象登记延迟清理。 */
@RestController
@RequestMapping("/assets/version")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class VersionDeleteController {
    private final ArtifactPrincipalResolver principals;
    private final VersionDeleteService deletion;

    /**
     * 删除目标版本，最后一个版本需明确确认资产级删除。
     * @param request 版本ID及资产级确认标记
     * @param httpRequest 用于解析Authorization中的站内用户令牌
     * @param response 设置禁止缓存
     * @return 删除快照、有效版本及对象清理安排
     */
    @PostMapping(value = "/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result<VersionDeleteResponse> delete(@Valid @RequestBody VersionDeleteRequest request,
            HttpServletRequest httpRequest, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(httpRequest.getHeader(HttpHeaders.AUTHORIZATION));
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        return Result.success(deletion.delete(principal, request));
    }
}
