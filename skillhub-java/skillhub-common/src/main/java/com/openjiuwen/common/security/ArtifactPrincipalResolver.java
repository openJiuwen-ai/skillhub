package com.openjiuwen.common.security;

/** 跨模块身份契约，由认证模块校验站内 Token 或群组级密钥。 */
public interface ArtifactPrincipalResolver {
    /** 解析 Authorization Bearer 凭据；未提供时匿名，无效凭据返回 401。 */
    ArtifactPrincipal resolve(String authorization);
}
