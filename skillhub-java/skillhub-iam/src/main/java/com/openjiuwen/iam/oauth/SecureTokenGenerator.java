package com.openjiuwen.iam.oauth;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * 安全随机令牌生成工具。
 *
 * <p>用于 OAuth state、一次性 oauth_session 与站内登录令牌，统一输出 URL 安全的 Base64 字符串，
 * 不含 {@code +}、{@code /}、{@code =}，可直接放入 URL、Redis key 与 Authorization 头。
 */
public final class SecureTokenGenerator {

    /** 安全随机数生成器 */
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /** 默认令牌字节数：生成 43 位字符串，与 Python token_urlsafe(32) 一致 */
    private static final int DEFAULT_BYTE_LENGTH = 32;

    /** 工具类禁止实例化。 */
    private SecureTokenGenerator() {
    }

    /**
     * 生成默认长度令牌（32 字节随机数）。
     *
     * @return URL 安全的随机令牌
     */
    public static String generate() {
        return generate(DEFAULT_BYTE_LENGTH);
    }

    /**
     * 生成指定字节长度的令牌。
     *
     * @param byteLength 随机字节数，必须大于 0
     * @return URL 安全的随机令牌
     */
    public static String generate(int byteLength) {
        if (byteLength <= 0) {
            throw new IllegalArgumentException("令牌随机字节数必须大于 0");
        }
        byte[] bytes = new byte[byteLength];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
