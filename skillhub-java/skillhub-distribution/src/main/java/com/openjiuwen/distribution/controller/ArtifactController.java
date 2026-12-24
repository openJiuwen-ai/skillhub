package com.openjiuwen.distribution.controller;

import com.openjiuwen.common.enums.DownloadSource;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.distribution.download.ArtifactDownloadService;
import com.openjiuwen.distribution.download.ArtifactMeta;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** 制品元数据查询和下载均要求用户登录，并继续检查资产及版本权限；版本前缀由公共MVC统一添加。 */
@RestController
@RequestMapping("/artifacts")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
public class ArtifactController {
    /** 两个入口复用统一令牌解析，取得已验证的站内用户身份。 */
    private final ArtifactPrincipalResolver principals;
    private final ArtifactDownloadService downloads;
    private final StorageService storage;

    /** 登录用户查询下载元数据；登录校验后继续检查资产及版本下载权限，响应禁止缓存。 */
    @GetMapping("/{assetId}/meta")
    public Result<ArtifactMeta> meta(@PathVariable @NotBlank @Size(max = 50) String assetId,
                                   @RequestParam(required = false) @Size(min = 1, max = 50) String versionId,
                                   HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        // 群组消费密钥不能代替站内用户登录；缺少或无效令牌按统一401处理。
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        return Result.success(downloads.meta(principal, assetId, versionId, request.getRemoteAddr()));
    }

    /**
     * 签发临时链接并返回 307，签名服务故障时降级为受鉴权保护的单范围流式下载。
     * 登录用户通过资产及版本下载权限校验后才能获取链接或文件，群组密钥不能代替用户登录。
     * 不信任客户端 X-Forwarded-For，代理来源解析由部署层统一配置。
     */
    @GetMapping("/{assetId}")
    public void download(@PathVariable @NotBlank @Size(max = 50) String assetId,
                         @RequestParam(required = false) @Size(min = 1, max = 50) String versionId,
                         @RequestParam(defaultValue = "web") DownloadSource source,
                         HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var principal = principals.resolve(request.getHeader(HttpHeaders.AUTHORIZATION));
        // 先校验用户登录，再进入资源鉴权、对象检查和下载流水，拒绝身份时不签名或读取对象。
        if (principal.userId() == null) {
            throw new BizException(principal.groupId() == null ? CommonErrorCode.UNAUTHORIZED : CommonErrorCode.FORBIDDEN);
        }
        var version = downloads.prepare(principal, assetId, versionId, source, request.getRemoteAddr());
        String fileName = assetId + "-" + version.getVersion() + ".zip";
        try {
            var uri = storage.presign(version.getFilePath(), fileName);
            response.setStatus(HttpServletResponse.SC_TEMPORARY_REDIRECT);
            response.setHeader(HttpHeaders.LOCATION, uri.toASCIIString());
            return;
        } catch (BizException ex) {
            if (ex.getCode() != CommonErrorCode.SERVICE_UNAVAILABLE.getCode()) {
                throw ex;
            }
        }
        // 降级仍使用同一已授权版本，保持 Range 与 Content-Length 一致。
        long total = version.getFileSize();
        long start = 0;
        long end = total - 1;
        String normalizedRange = null;
        String header = request.getHeader(HttpHeaders.RANGE);
        if (header != null) {
            try {
                var ranges = HttpRange.parseRanges(header);
                if (ranges.size() != 1) {
                    throw new IllegalArgumentException("仅支持单段范围");
                }
                start = ranges.get(0).getRangeStart(total);
                end = ranges.get(0).getRangeEnd(total);
                if (start < 0 || start >= total || end < start) {
                    throw new IllegalArgumentException("范围不可满足");
                }
                normalizedRange = "bytes=" + start + "-" + end;
            } catch (IllegalArgumentException ex) {
                response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + total);
                return;
            }
        }
        try (InputStream input = storage.open(version.getFilePath(), normalizedRange)) {
            response.setStatus(normalizedRange == null ? 200 : 206);
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString());
            response.setContentLengthLong(end - start + 1);
            if (normalizedRange != null) {
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + total);
            }
            input.transferTo(response.getOutputStream());
        }
    }
}
