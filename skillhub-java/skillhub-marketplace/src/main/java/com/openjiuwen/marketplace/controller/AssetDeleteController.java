package com.openjiuwen.marketplace.controller;

import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.marketplace.lifecycle.AssetDeleteRequest;
import com.openjiuwen.marketplace.lifecycle.AssetDeleteResponse;
import com.openjiuwen.marketplace.lifecycle.VersionDeleteService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 作者或系统管理员整体删除废弃资产；复用版本删除的事务、权限和对象清理编排。 */
@RestController
@RequestMapping("/assets")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class AssetDeleteController {
    /** 统一登录解析器，不接受请求体或查询参数指定操作者。 */
    private final ArtifactPrincipalResolver principals;
    /** 共用删除服务，同一事务删除全部版本，不逐个调用独立版本删除接口。 */
    private final VersionDeleteService deletion;

    /** 按资产ID删除整项废弃资产；业务层同时校验登录主体、当前角色、归属及任务状态。 */
    @PostMapping(value = "/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Result<AssetDeleteResponse> delete(@Valid @RequestBody AssetDeleteRequest request,
            HttpServletRequest httpRequest, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(httpRequest.getHeader(HttpHeaders.AUTHORIZATION));
        if (principal == null || principal.userId() == null || principal.groupId() != null
                || principal.consumerType() != ConsumerType.USER) {
            throw new BizException(principal != null && principal.groupId() != null
                    ? CommonErrorCode.FORBIDDEN : CommonErrorCode.UNAUTHORIZED);
        }
        return Result.success(deletion.deleteAsset(principal, request));
    }
}
