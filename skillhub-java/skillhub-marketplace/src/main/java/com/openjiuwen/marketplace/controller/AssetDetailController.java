package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.detail.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.*;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

/** 资产详情和版本列表均要求用户登录，复用统一资源权限规则，不受存储/检索开关影响。 */
@RestController
@RequestMapping("/assets")
@RequiredArgsConstructor
public class AssetDetailController {
    /** 两个入口复用统一令牌解析，取得可信的站内用户身份。 */
    private final ArtifactPrincipalResolver principals;
    /** 详情聚合及版本分页，不在Controller手写权限规则。 */
    private final AssetDetailQueryService queries;

    /** 登录用户查询获准查看的详情，有效版本、管理展示版本及个人状态均使用可信主体聚合。 */
    @GetMapping("/{assetId}")
    public Result<AssetDetailResponse> detail(@PathVariable @NotBlank @Size(max = 50) String assetId,
                                            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        // 先验证站内用户登录，再校验资源权限及读取个人状态；群组密钥不能替代用户登录。
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        return Result.success(queries.detail(principal, assetId));
    }

    /** 登录后按授权范围分页；作者及管理员的全部状态查看能力只采用可信身份及统一权限结果。 */
    @GetMapping("/{assetId}/versions")
    public Result<PageResult<AssetVersionView>> versions(@PathVariable @NotBlank @Size(max = 50) String assetId,
            @Valid @ModelAttribute AssetVersionPageQuery query, HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        // 登录只解决接口准入，版本授权范围及管理查看能力仍由统一服务判定。
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        return Result.success(queries.versions(principal, assetId, query));
    }
}
