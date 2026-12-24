package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.market.*;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

/** 正常市场匿名查询，草稿及废弃资产要求用户登录；公共MVC补充/api/v1前缀。 */
@RestController
@RequestMapping("/assets")
@RequiredArgsConstructor
public class AssetMarketController {
    /** 市场查询编排，不在Controller重复实现检索或版本规则。 */
    private final MarketAssetQueryService market;
    /** 管理分支解析站内令牌，不能使用客户端用户ID或群组创建者代替本人。 */
    private final ArtifactPrincipalResolver principals;
    /** 草稿沿用查看权限，废弃资产使用本人管理权限，正常公开列表不执行登录权限校验。 */
    private final SystemPermissionEvaluator permissions;

    /** published保持匿名；管理分支严格解析原始令牌，避免公开Filter的匿名回退绕过登录。 */
    @GetMapping
    public Result<MarketAssetPage> list(@Valid @ModelAttribute MarketAssetQuery query,
                                        HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        query.validateMode();
        if (query.isDraft() || query.isDeprecated()) {
            var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
            if (principal == null || principal.userId() == null || principal.groupId() != null
                    || principal.consumerType() != ConsumerType.USER) {
                throw new BizException(principal != null && principal.groupId() != null
                        ? CommonErrorCode.FORBIDDEN : CommonErrorCode.UNAUTHORIZED);
            }
            permissions.require(principal, query.isDeprecated() ? RolePermissions.ASSET_MANAGE_OWN : RolePermissions.ASSET_VIEW);
            return Result.success(market.list(principal, query));
        }
        return Result.success(market.list(query));
    }
}
