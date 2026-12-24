package com.openjiuwen.marketplace.review.model.internal;

import com.openjiuwen.common.security.AccessPrincipal;

/**
 * 当前操作人信息，用于配置变更写入审计日志。
 *
 * @param userId 用户 ID
 * @param userName 用户名称
 */
public record OperatorInfo(String userId, String userName) {

    /**
     * 从统一认证主体生成操作人信息，调用方需先保证是真实登录用户。
     *
     * @param principal 当前登录主体
     * @return 操作人信息
     */
    public static OperatorInfo from(AccessPrincipal principal) {
        return new OperatorInfo(principal.getUserId(), principal.getName());
    }
}
