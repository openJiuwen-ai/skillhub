package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.files.VersionFileQueryService;
import com.openjiuwen.marketplace.files.VersionFilesResponse;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

/** 登录用户的版本包内文件清单接口，按可信身份检查资产及指定版本权限，不读取文件内容。 */
@RestController
@RequestMapping("/assets")
@RequiredArgsConstructor
public class VersionFilesController {
    /** 复用现有站内用户令牌解析，不接受客户端用户ID或角色作为身份。 */
    private final ArtifactPrincipalResolver principals;
    private final VersionFileQueryService queries;

    /**
     * 登录后查询获准访问的指定版本文件元数据，不受对象存储或检索开关影响。
     * @param assetId 资产ID，1～50字符
     * @param versionId 指定版本ID，1～50字符
     * @param request 用于解析Authorization中的登录令牌
     * @param response 用于设置禁止缓存响应头
     * @return 公共Result包装的文件清单
     */
    @GetMapping("/{assetId}/versions/{versionId}/files")
    public Result<VersionFilesResponse> files(@PathVariable @NotBlank @Size(max = 50) String assetId,
            @PathVariable @NotBlank @Size(max = 50) String versionId,
            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        // 群组消费密钥不能代替用户登录；登录通过后仍由统一服务检查版本归属及可见范围。
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        return Result.success(queries.query(principal, assetId, versionId));
    }
}
