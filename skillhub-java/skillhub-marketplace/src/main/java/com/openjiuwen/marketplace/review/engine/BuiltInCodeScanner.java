package com.openjiuwen.marketplace.review.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.StringCodeEnums;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.storage.StorageKeyBuilder;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import com.openjiuwen.marketplace.service.MarketAssetFilesService;
import com.openjiuwen.marketplace.validation.PackageFileInfo;
import com.openjiuwen.marketplace.validation.PackageInspectionEngine;
import com.openjiuwen.marketplace.validation.SkillFlatPackageFormat;
import com.openjiuwen.marketplace.validation.PackageValidationContext;
import com.openjiuwen.marketplace.validation.PackageValidationException;
import com.openjiuwen.marketplace.validation.PackageValidationResult;
import com.openjiuwen.marketplace.validation.ValidationIssue;
import com.openjiuwen.marketplace.validation.ValidatedPackage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 内置代码扫描执行器。
 *
 * <p>扫描对象是对象存储中已经落库的版本包，而不是数据库里的文件清单快照。执行时按版本记录读取
 * 真实 ZIP，校验大小和 SHA-256，复用公共包检查引擎执行 ZIP 安全、元数据、六类资产规则及基础内容检查，
 * 再核对实际包文件与 {@code market_asset_files} 清单一致。</p>
 *
 * <p>检查发现项分为两级：必要检查不通过（blocker）返回扫描失败并阻塞审核；非必要提示（warning）
 * 在扫描通过时写入 verdict 提示。内置扫描不执行包内代码、不访问外网，也不接入大模型。
 * 文本内容的提示词注入、外联地址、供应链和权限配置等审核深度规则由 {@link ReviewContentScanner} 执行。</p>
 */
@Component
public class BuiltInCodeScanner {

    private static final Logger log = LoggerFactory.getLogger(BuiltInCodeScanner.class);

    /** 高危可执行文件后缀 */
    private static final List<String> RISKY_EXTENSIONS = List.of(
            ".exe", ".dll", ".bat", ".cmd", ".msi", ".scr", ".com");

    /** 敏感文件名（精确匹配小写文件名） */
    private static final Set<String> SENSITIVE_FILE_NAMES = Set.of(
            "id_rsa", "id_ed25519", "id_ecdsa", "id_dsa", ".env", "credentials",
            "credentials.json", ".npmrc", ".netrc", ".pypirc", ".git-credentials");

    /** 敏感文件后缀 */
    private static final List<String> SENSITIVE_EXTENSIONS = List.of(
            ".pem", ".key", ".p12", ".pfx", ".jks");

    /** 敏感目录段 */
    private static final List<String> SENSITIVE_PATH_SEGMENTS = List.of(
            ".ssh/", ".aws/", ".gnupg/");

    private final MarketAssetFilesService assetFilesService;
    private final MarketAssetVersionsService versionsService;
    private final MarketAssetsService assetsService;
    private final PackageInspectionEngine inspectionEngine;
    private final StorageService storageService;
    private final ReviewContentScanner contentScanner = new ReviewContentScanner();

    /**
     * Spring 注入可选对象存储，未启用存储时仍保留扫描 Bean，但执行扫描会返回明确失败原因。
     *
     * @param assetFilesService 版本包文件清单服务
     * @param versionsService   版本表服务
     * @param assetsService     资产主表服务
     * @param inspectionEngine  公共包检查引擎
     * @param storageProvider   对象存储提供者
     */
    @Autowired
    public BuiltInCodeScanner(MarketAssetFilesService assetFilesService,
                              MarketAssetVersionsService versionsService,
                              MarketAssetsService assetsService,
                              PackageInspectionEngine inspectionEngine,
                              ObjectProvider<StorageService> storageProvider) {
        this(assetFilesService, versionsService, assetsService, inspectionEngine, storageProvider.getIfAvailable());
    }

    /**
     * 直接构造扫描执行器，供测试和显式注入使用。
     *
     * @param assetFilesService 版本包文件清单服务
     * @param versionsService   版本表服务
     * @param assetsService     资产主表服务
     * @param inspectionEngine  公共包检查引擎
     * @param storageService    对象存储服务，可为空
     */
    public BuiltInCodeScanner(MarketAssetFilesService assetFilesService,
                              MarketAssetVersionsService versionsService,
                              MarketAssetsService assetsService,
                              PackageInspectionEngine inspectionEngine,
                              StorageService storageService) {
        this.assetFilesService = assetFilesService;
        this.versionsService = versionsService;
        this.assetsService = assetsService;
        this.inspectionEngine = inspectionEngine;
        this.storageService = storageService;
    }

    /**
     * 执行内置代码扫描。
     *
     * @param target 扫描目标信息
     * @return 扫描结果
     */
    public ScanNodeResult scan(ReviewTarget target) {
        if (target == null || isBlank(target.assetId()) || isBlank(target.versionId())) {
            return ScanNodeResult.failure("内置代码扫描缺少资产或版本信息");
        }
        if (storageService == null) {
            return ScanNodeResult.failure("对象存储未启用，无法读取版本包");
        }
        MarketAssets asset = assetsService.getById(target.assetId());
        if (asset == null) {
            return ScanNodeResult.failure("内置代码扫描未找到资产记录");
        }
        AssetType assetType = StringCodeEnums.fromCodeOrNull(AssetType.class, asset.getAssetType());
        if (assetType == null) {
            return ScanNodeResult.failure("内置代码扫描无法识别资产类型: " + asset.getAssetType());
        }
        MarketAssetVersions version = versionsService.getById(target.versionId());
        if (version == null) {
            return ScanNodeResult.failure("内置代码扫描未找到版本记录");
        }
        if (!asset.getAssetId().equals(version.getAssetId())) {
            return ScanNodeResult.failure("版本记录与资产不匹配");
        }
        String filePath = trimToNull(version.getFilePath());
        if (filePath == null || !StorageKeyBuilder.matchesPackage(asset.getAssetId(), version.getVersion(), filePath)) {
            return ScanNodeResult.failure("版本包对象路径不合法");
        }
        if (version.getFileSize() == null || isBlank(version.getArtifactSha256())) {
            return ScanNodeResult.failure("版本记录缺少包大小或 SHA-256");
        }
        List<MarketAssetFiles> storedFiles = assetFilesService.list(
                new LambdaQueryWrapper<MarketAssetFiles>()
                        .eq(MarketAssetFiles::getVersionId, target.versionId())
                        .orderByAsc(MarketAssetFiles::getPath)
                        .orderByAsc(MarketAssetFiles::getFileId));
        if (storedFiles.isEmpty()) {
            return ScanNodeResult.failure("内置代码扫描未找到版本包文件清单，无法完成扫描");
        }
        // 文件清单与实际 ZIP 均须满足平铺规范，历史清单不能绕过上传与审核的统一规则。
        if (assetType == AssetType.SKILL) {
            try {
                SkillFlatPackageFormat.requirePaths(storedFiles.stream().map(MarketAssetFiles::getPath).toList());
            } catch (PackageValidationException ex) {
                return ScanNodeResult.failure("Skill只支持根目录plugin.yaml和SKILL.md的平铺包，不支持旧格式或混合目录");
            }
        }
        PackageValidationContext context = PackageValidationContext.builder()
                .expectedName(asset.getName())
                .expectedType(assetType)
                .expectedVersion(version.getVersion())
                .expectedSize(version.getFileSize())
                .expectedSha256(version.getArtifactSha256())
                .publisherId(asset.getPublisherId())
                .build();
        PackageValidationResult result;
        ReviewContentScanner.Result contentResult;
        try (InputStream input = storageService.open(filePath, null);
             ValidatedPackage validated = inspectionEngine.validate(input, "package.zip", context)) {
            result = validated.result();
            contentResult = contentScanner.scan(validated, result);
        } catch (PackageValidationException ex) {
            return ScanNodeResult.failure("内置代码扫描未通过：" + ex.getMessage());
        } catch (BizException ex) {
            if (isNotFound(ex)) {
                return ScanNodeResult.failure("版本包对象不存在: " + filePath);
            }
            return ScanNodeResult.failure("版本包读取失败：" + ex.getMessage());
        } catch (IOException ex) {
            return ScanNodeResult.failure("版本包读取失败");
        } catch (RuntimeException ex) {
            log.error("内置代码扫描执行异常 assetId={}, versionId={}", target.assetId(), target.versionId(), ex);
            return ScanNodeResult.failure("内置代码扫描执行失败");
        }

        List<String> errors = new ArrayList<>(contentResult.blockers());
        List<String> warnings = new ArrayList<>(contentResult.warnings());
        for (ValidationIssue issue : result.warnings()) {
            warnings.add(formatIssue(issue));
        }
        boolean metadataWarning = false;
        for (PackageFileInfo file : result.files()) {
            String path = file.path();
            String lowerPath = path.toLowerCase(Locale.ROOT);
            String fileName = lowerPath.contains("/")
                    ? lowerPath.substring(lowerPath.lastIndexOf('/') + 1) : lowerPath;
            if (lowerPath.contains(".git/") || lowerPath.contains("__macosx/")) {
                metadataWarning = true;
            }
            for (String segment : SENSITIVE_PATH_SEGMENTS) {
                if (lowerPath.contains(segment)) {
                    errors.add("发现敏感目录路径: " + path);
                    break;
                }
            }
            for (String ext : RISKY_EXTENSIONS) {
                if (fileName.endsWith(ext)) {
                    errors.add("发现高危可执行文件: " + path);
                    break;
                }
            }
            if (SENSITIVE_FILE_NAMES.contains(fileName)) {
                errors.add("发现疑似敏感凭证文件: " + path);
            } else {
                for (String ext : SENSITIVE_EXTENSIONS) {
                    if (fileName.endsWith(ext)) {
                        errors.add("发现疑似敏感凭证文件: " + path);
                        break;
                    }
                }
            }
        }
        if (metadataWarning) {
            warnings.add("包内包含 .git 或 __MACOSX 元数据文件");
        }
        errors.addAll(compareFileList(result.files(), storedFiles));
        if (!errors.isEmpty()) {
            return ScanNodeResult.failure("内置代码扫描未通过：" + String.join("；", errors));
        }
        StringBuilder verdict = new StringBuilder("内置代码扫描通过（")
                .append(assetType.getLabel()).append("，").append(assetType.getCode())
                .append("）：已校验存储包完整性，共检查 ")
                .append(result.files().size()).append(" 个文件");
        if (!warnings.isEmpty()) {
            verdict.append("；提示：").append(String.join("；", warnings));
        }
        return ScanNodeResult.success(verdict.toString());
    }

    /**
     * 核对实际包文件与版本文件清单，路径和基础指纹必须一致，避免扫描对象与展示/下载对象漂移。
     *
     * @param actualFiles 实际 ZIP 文件清单
     * @param storedFiles 数据库文件清单
     * @return 不一致项列表
     */
    private List<String> compareFileList(List<PackageFileInfo> actualFiles, List<MarketAssetFiles> storedFiles) {
        List<String> errors = new ArrayList<>();
        Map<String, PackageFileInfo> actualByPath = new TreeMap<>();
        for (PackageFileInfo file : actualFiles) {
            actualByPath.put(file.path(), file);
        }
        Map<String, MarketAssetFiles> storedByPath = new TreeMap<>();
        for (MarketAssetFiles stored : storedFiles) {
            String path = stored.getPath();
            if (isBlank(path)) {
                errors.add("版本文件清单存在空路径记录");
                continue;
            }
            if (storedByPath.putIfAbsent(path, stored) != null) {
                errors.add("版本文件清单存在重复路径: " + path);
            }
        }
        for (String path : actualByPath.keySet()) {
            if (!storedByPath.containsKey(path)) {
                errors.add("版本文件清单缺少包内文件: " + path);
            }
        }
        for (String path : storedByPath.keySet()) {
            if (!actualByPath.containsKey(path)) {
                errors.add("版本文件清单包含包内不存在的文件: " + path);
            }
        }
        for (Map.Entry<String, PackageFileInfo> entry : actualByPath.entrySet()) {
            MarketAssetFiles stored = storedByPath.get(entry.getKey());
            if (stored != null && !sameFileMetadata(stored, entry.getValue())) {
                errors.add("版本文件清单与包内文件不一致: " + entry.getKey());
            }
        }
        return errors;
    }

    /**
     * 比较数据库文件记录与包内实际文件的基础元数据。
     *
     * @param stored 数据库文件记录
     * @param actual 包内文件信息
     * @return 一致返回 true
     */
    private boolean sameFileMetadata(MarketAssetFiles stored, PackageFileInfo actual) {
        if (stored.getFileSize() == null
                || !stored.getFileSize().trim().equals(Long.toString(actual.fileSize()))) {
            return false;
        }
        if (stored.getFileSha256() == null
                || !stored.getFileSha256().equalsIgnoreCase(actual.fileSha256())) {
            return false;
        }
        if (!Objects.equals(stored.getContentType(), actual.contentType())) {
            return false;
        }
        int expectedIcon = actual.isIcon() ? 1 : 0;
        return stored.getIsIcon() != null && stored.getIsIcon() == expectedIcon;
    }

    /** 统一拼接公共引擎提示，避免输出未脱敏配置正文。 */
    private String formatIssue(ValidationIssue issue) {
        return "[" + issue.rule() + "] " + issue.file() + " " + issue.field() + " " + issue.message();
    }

    /** 对象存储不存在错误转为可定位的包缺失提示。 */
    private boolean isNotFound(BizException ex) {
        return ex.getCode() == CommonErrorCode.NOT_FOUND.getCode();
    }

    /** 判断文本为空或仅空白。 */
    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 去除首尾空白，空白返回 null。 */
    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
