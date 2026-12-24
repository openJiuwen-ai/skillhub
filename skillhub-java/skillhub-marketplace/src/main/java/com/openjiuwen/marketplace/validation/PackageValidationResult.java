package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.enums.AssetType;
import java.util.List;

/**
 * 完整校验成功的资产元数据，不携带临时绝对路径和存储凭证，可直接作为接口 VO。
 * @param assetType 后端实际识别的六类资产编码
 * @param name plugin.yaml 中的包标识
 * @param displayName 市场显示名称
 * @param description 资产简介
 * @param version 三段数字版本号
 * @param author 包声明作者，不用于认定发布者身份
 * @param tags 包声明的原始标签
 * @param fileSize 原始 ZIP 字节数，不是解压总大小
 * @param artifactSha256 原始 ZIP 的 SHA-256
 * @param files 相对外层包根的文件清单与指纹
 * @param warnings 策略告警列表，当前命中阻断规则时直接失败
 */
public record PackageValidationResult(AssetType assetType, String name, String displayName, String description,
                                      String version, String author, List<String> tags, long fileSize,
                                      String artifactSha256, List<PackageFileInfo> files, List<ValidationIssue> warnings) {
    /** 防御性复制集合，防止跨调用修改已完成的校验结果。 */
    public PackageValidationResult {
        tags = List.copyOf(tags);
        files = List.copyOf(files);
        warnings = List.copyOf(warnings);
    }
}
