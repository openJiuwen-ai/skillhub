package com.openjiuwen.common.redis;

/** 制品下载请求限流键，TTL 为一分钟，不缓存签名链接或授权结果。 */
public final class ArtifactRedisKeys {
    /** 工具类禁止实例化。 */
    private ArtifactRedisKeys() { }

    /** 使用主体及来源 IP 的不可逆摘要生成限流键。 */
    public static String requestRate(String subjectHash) {
        // 保留旧动态键段校验，不能因迁移常量而允许冒号、空白或缺失标识进入Redis key。
        if (subjectHash == null || subjectHash.isBlank() || subjectHash.indexOf(':') >= 0
                || subjectHash.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Redis限流业务标识不能为空或包含冒号、空白字符");
        }
        return RedisKeyConstants.RATE_ARTIFACT_PREFIX + subjectHash;
    }
}
