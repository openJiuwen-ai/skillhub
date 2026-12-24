package com.openjiuwen.common.security;

import com.openjiuwen.common.enums.ConsumerType;

/** 资产访问主体。仅包含已验证身份，不携带原始 Token、群组密钥或客户端提供的角色。 */
public record ArtifactPrincipal(String userId, String groupId, ConsumerType consumerType, String consumerId) {
    /** 创建匿名访问主体。 */
    public static ArtifactPrincipal anonymous() {
        return new ArtifactPrincipal(null, null, ConsumerType.ANONYMOUS, null);
    }
}
