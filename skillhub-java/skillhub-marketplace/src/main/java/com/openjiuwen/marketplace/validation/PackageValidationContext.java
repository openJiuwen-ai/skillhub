package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.enums.AssetType;
import lombok.Builder;

/** 由业务层提供的可信约束。publisherId 来自服务端身份接入点，不能使用包内author或客户端字段替代。 */
@Builder
public record PackageValidationContext(String expectedName, AssetType expectedType, String expectedVersion,
                                       Long expectedSize, String expectedSha256, String publisherId) {
    /** 创建无业务预期约束的上下文，外部资产引用仍需通过引用检查。 */
    public static PackageValidationContext empty() {
        return new PackageValidationContext(null, null, null, null, null, null);
    }

    /** 使用存储回执约束本次实际读取字节，保留发布者和版本约束。 */
    public PackageValidationContext withArtifact(long size, String sha256) {
        return new PackageValidationContext(expectedName, expectedType, expectedVersion, size, sha256, publisherId);
    }
}
