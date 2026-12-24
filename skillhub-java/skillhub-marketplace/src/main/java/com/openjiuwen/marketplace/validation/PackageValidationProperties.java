package com.openjiuwen.marketplace.validation;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 资产包资源限制。默认值落实 V3.1 上限，附加解析限制用于约束不可信配置。 */
@Getter
@Setter
@Validated
@ConfigurationProperties("skillhub.validation")
public class PackageValidationProperties {
    /** ZIP 压缩体积上限，与暂存上传的默认上限一致。 */
    @Min(1) @Max(536870912L)
    private long maxCompressedBytes = 536870912L;
    /** 实际解压字节数上限。 */
    @Min(1) @Max(536870912L)
    private long maxUncompressedBytes = 536870912L;
    /** 普通文件最大数量，不含目录。 */
    @Min(1) @Max(1000)
    private int maxFiles = 1000;
    /** 包括目录的条目数，避免空目录耗尽资源。 */
    @Min(1) @Max(10000)
    private int maxEntries = 2000;
    /** 单条目及整包实际压缩比上限。 */
    @Min(1) @Max(50)
    private int maxCompressionRatio = 50;
    /** 单个 YAML/JSON 入口配置的字节数上限。 */
    @Min(1) @Max(4194304)
    private int maxConfigBytes = 1048576;
    /** SKILL.md 头部 YAML 字节数上限。 */
    @Min(1) @Max(1048576)
    private int maxFrontmatterBytes = 65536;
    /** YAML/JSON 配置结构深度。 */
    @Min(1) @Max(100)
    private int maxDepth = 50;
    /** YAML 语法节点数上限。 */
    @Min(1) @Max(100000)
    private int maxYamlNodes = 10000;
    /** 图标最大字节数。 */
    @Min(1) @Max(4194304)
    private int maxIconBytes = 2097152;
}
