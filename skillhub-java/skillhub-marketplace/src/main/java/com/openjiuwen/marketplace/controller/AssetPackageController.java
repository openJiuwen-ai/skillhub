package com.openjiuwen.marketplace.controller;

import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.marketplace.publication.AssetPublicationConflictChecker;
import com.openjiuwen.marketplace.validation.PackageValidationContext;
import com.openjiuwen.marketplace.validation.PackageValidationResult;
import com.openjiuwen.marketplace.validation.ValidationPipeline;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/** 资产包预校验接口，解析完整 ZIP 并检查全局资产标识或目标资产的版本。 */
@RestController
@RequestMapping("/assets")
@RequiredArgsConstructor
public class AssetPackageController {
    private final ArtifactPrincipalResolver principals;
    private final ValidationPipeline pipeline;
    private final AssetPublicationConflictChecker conflicts;

    /**
     * 接收登录用户的完整 ZIP。全局 WebMvcConfig 自动补充 /api/v1，接口不受 MinIO 开关影响。
     * @param file 必填的 ZIP 文件
     * @param assetId 已有资产 ID；缺省时按首次创建检查标识唯一性
     * @param expectedName 可选预期包名，编辑已有资产时用于防止身份漂移
     * @param expectedType 可选预期类型，按公共 AssetType 字符串编码绑定
     * @param expectedVersion 可选预期版本；版本冲突使用 ZIP 中解析出的版本号检查
     * @return 元数据、相对文件清单、文件及整包 SHA-256，不包含配置正文
     */
    @PostMapping(value = "/validate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<PackageValidationResult> validate(@RequestPart("file") MultipartFile file,
            @RequestParam(required = false) @Size(min = 1, max = 50) String assetId,
            @RequestParam(required = false) @Size(min = 1, max = 128)
            @Pattern(regexp = "[a-z0-9]+(?:-[a-z0-9]+)*") String expectedName,
            @RequestParam(required = false) AssetType expectedType,
            @RequestParam(required = false) @Size(min = 1, max = 50)
            @Pattern(regexp = "[0-9]+\\.[0-9]+\\.[0-9]+") String expectedVersion,
            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        if (principal.groupId() != null) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (principal.userId() == null || principal.consumerType() != ConsumerType.USER) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        if (file.isEmpty()) throw new BizException(CommonErrorCode.PARAM_INVALID, "ZIP 文件不能为空");
        String publisherId = principal.userId();
        var original = assetId == null ? null : conflicts.requireOwnedAsset(publisherId, assetId);
        // 已有资产的标识和类型以库中记录为准，调用方的预期值必须与目标一致。
        if (original != null) {
            var storedType = AssetType.fromCode(original.getAssetType());
            if ((expectedName != null && !expectedName.equals(original.getName()))
                    || (expectedType != null && expectedType != storedType)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "预期包名或类型与目标资产不一致");
            }
            expectedName = original.getName();
            expectedType = storedType;
        }
        var context = new PackageValidationContext(expectedName, expectedType, expectedVersion, null, null, publisherId);
        try (var input = file.getInputStream(); var validated = pipeline.validate(input, file.getOriginalFilename(), context)) {
            var metadata = validated.result();
            conflicts.requireAvailable(original, metadata);
            return Result.success(metadata);
        } catch (IOException ex) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "上传文件暂时无法读取");
        }
    }
}
