package com.openjiuwen.iam.controller;

import com.openjiuwen.iam.dto.GroupKeyAuthResponse;
import com.openjiuwen.iam.service.GroupKeyService;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * 群组访问密钥鉴权接口。
 *
 * <p>请求通过 {@code Authorization: Bearer <skh_u_ 密钥>}、{@code X-Group-Key} 或
 * {@code X-System-Token} 携带群组访问密钥；{@code AuthFilter} 完成密钥校验并写入访问主体，
 * 本接口返回该密钥所属群组及当前可访问的授权范围。删除密钥或群组后请求在 Filter 阶段直接返回 401。
 */
@RestController
@RequestMapping("/groups/key")
public class GroupKeyController {

    private final GroupKeyService groupKeyService;

    /**
     * 构造群组访问密钥鉴权 Controller。
     *
     * @param groupKeyService 群组访问密钥鉴权服务
     */
    public GroupKeyController(GroupKeyService groupKeyService) {
        this.groupKeyService = groupKeyService;
    }

    /**
     * 查询当前群组访问密钥的鉴权结果与授权范围。
     *
     * <p>GET 与 POST 均可访问。仅群组访问密钥主体可调用，普通登录用户调用返回 403；
     * 未携带有效凭据、密钥格式非法、密钥已删除或所属群组已删除均返回 401。
     *
     * @param request HTTP 请求
     * @return 群组与授权范围
     */
    @RequestMapping(value = "/auth", method = {RequestMethod.GET, RequestMethod.POST})
    public Result<GroupKeyAuthResponse> auth(HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(groupKeyService.resolveAuthorizedScope(principal));
    }
}
