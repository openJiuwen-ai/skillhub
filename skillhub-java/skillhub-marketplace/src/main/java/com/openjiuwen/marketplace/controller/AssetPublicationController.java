package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.publication.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;

/** 上传送审和草稿保存均使用真实登录发布者，复用同一包保存能力及资产归属规则。 */
@RestController
@RequestMapping("/assets")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class AssetPublicationController {
    /** 复用站内令牌解析，表单用户ID及包内作者不能替代登录身份。 */
    private final ArtifactPrincipalResolver principals;
    private final AssetPublicationService publications;

    /** 对发布及草稿表单去除首尾空白，选填空字符串按未传处理，避免Apifox勾选空值触发长度错误。 */
    @InitBinder({"publicationOptions", "draftOptions"})
    public void normalizeOptions(WebDataBinder binder) {
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    /**
     * 接收ZIP直接送审，或提交已有草稿版本；成功不等于上架，草稿提交复用原对象。
     * @param file 新上传的标准ZIP；提交已有草稿时不传
     * @param options 首次发布或追加版本选项
     * @param request 用于读取Authorization中的登录令牌
     * @param response 用于设置禁止缓存响应头
     * @return 公共Result包装的送审受理结果
     */
    @PostMapping(value = "/create", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<PublicationResponse> create(@RequestPart(value = "file", required = false) MultipartFile file,
            @Valid @ModelAttribute("publicationOptions") PublicationOptions options,
            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        // 发布权限和资产归属由业务边界再次检查；此处仅允许真实用户登录，群组密钥不能代替。
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        if (options.getVersionId() != null) {
            if (file != null) throw new BizException(CommonErrorCode.PARAM_INVALID, "提交已有草稿时不能同时上传file");
            return Result.success(publications.submitDraft(principal, options));
        }
        if (file == null || file.isEmpty()) throw new BizException(CommonErrorCode.PARAM_INVALID, "ZIP文件不能为空");
        try (var input = file.getInputStream()) {
            return Result.success(publications.publish(principal, input, file.getOriginalFilename(), options));
        } catch (IOException failure) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "上传文件暂时无法读取");
        }
    }

    /**
     * 保存完整ZIP为新草稿版本，不送审、不生成对外有效版本，同版本返回409且不覆盖。
     * @param file 标准ZIP资产包
     * @param options 首次创建或继续保存未送审草稿资产，已发布资产不允许保存草稿；tags必传
     * @param request 用于读取Authorization中的登录令牌
     * @param response 用于禁止缓存保存结果
     * @return 公共Result包装的草稿版本标识及指纹
     */
    @PostMapping(value = "/draft/save", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<DraftResponse> saveDraft(@RequestPart("file") MultipartFile file,
            @Valid @ModelAttribute("draftOptions") DraftSaveOptions options,
            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        // 草稿同样要求用户登录，发布者和草稿归属均不能由表单参数或群组密钥创建者提供。
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        if (file.isEmpty()) throw new BizException(CommonErrorCode.PARAM_INVALID, "ZIP文件不能为空");
        try (var input = file.getInputStream()) {
            return Result.success(publications.saveDraft(principal, input, file.getOriginalFilename(), options));
        } catch (IOException failure) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "上传文件暂时无法读取");
        }
    }
}
