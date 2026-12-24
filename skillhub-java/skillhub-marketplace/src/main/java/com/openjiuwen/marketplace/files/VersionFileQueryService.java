package com.openjiuwen.marketplace.files;

import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import com.openjiuwen.marketplace.service.MarketAssetFilesService;
import com.openjiuwen.marketplace.validation.PackageFileInfo;
import com.openjiuwen.common.enums.AssetAccessAction;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.AssetAccessEvaluator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Arrays;
import java.util.Objects;

/** 版本文件清单只读编排：按可信主体复用统一读取权限，先核对资产及版本，再查询文件元数据。 */
@Service
@RequiredArgsConstructor
public class VersionFileQueryService {
    private final AssetAccessEvaluator access;
    private final MarketAssetFilesService files;

    /**
     * 查询当前登录用户获准访问的指定版本，不访问MinIO或重算文件摘要。
     * @param principal 由入口统一解析并验证的用户身份
     * @param assetId 资产ID
     * @param versionId 指定版本ID，失败不自动回退
     * @return 安全文件清单，无文件记录时files为空列表
     */
    @Transactional(readOnly = true)
    public VersionFilesResponse query(ArtifactPrincipal principal, String assetId, String versionId) {
        // 使用真实用户身份保留私有授权及管理查看规则，指定版本被拒绝时不回退其他版本。
        var decision = access.decide(Objects.requireNonNull(principal, "principal"), AssetAccessAction.LIST_FILES, assetId, versionId);
        var records = files.findByVersion(decision.targetVersion().getVersionId());
        var result = records.stream().map(this::project).toList();
        if (result.stream().filter(PackageFileInfo::isIcon).count() > 1) {
            throw invalidMetadata();
        }
        return new VersionFilesResponse(assetId, versionId, result);
    }

    /** 核对历史数据后再投影，大小非法时明确422，不能伪造0或向外暴露绝对路径。 */
    private PackageFileInfo project(MarketAssetFiles file) {
        String path = file.getPath();
        if (path == null || path.isBlank() || path.length() > 512 || path.startsWith("/")
                || path.contains("\\") || path.contains(":") || path.chars().anyMatch(Character::isISOControl)
                || Arrays.stream(path.split("/", -1)).anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals(".."))
                || (file.getFileSha256() != null && !file.getFileSha256().matches("[a-fA-F0-9]{64}"))
                || file.getIsIcon() == null || (file.getIsIcon() != 0 && file.getIsIcon() != 1)) {
            throw invalidMetadata();
        }
        long size;
        try {
            if (file.getFileSize() == null || !file.getFileSize().matches("[0-9]+")) throw new NumberFormatException();
            size = Long.parseLong(file.getFileSize());
        } catch (NumberFormatException failure) {
            throw new BizException(CommonErrorCode.BUSINESS_ERROR, "文件清单大小不合法");
        }
        return new PackageFileInfo(path, size, file.getFileSha256(), file.getContentType(), file.getIsIcon() == 1);
    }

    /** 不在错误提示中回显损坏路径、文件内容或其他内部字段。 */
    private BizException invalidMetadata() {
        return new BizException(CommonErrorCode.BUSINESS_ERROR, "文件清单元数据不合法");
    }
}
