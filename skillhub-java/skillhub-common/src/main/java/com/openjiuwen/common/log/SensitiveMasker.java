package com.openjiuwen.common.log;

import java.util.regex.Pattern;

/**
 * 敏感信息脱敏工具。
 *
 * <p>使用约定：
 * <ul>
 *     <li>日志中禁止直接输出密码、令牌、密钥、Authorization 等敏感值；
 *         必须通过本工具或 {@link SensitiveLogMasker} 脱敏</li>
 *     <li>{@link #maskText(String)} 用于自由文本（日志消息、SQL 参数、异常信息），
 *         自动识别 key=value / key:value 形式的敏感键以及手机号、身份证号、邮箱</li>
 *     <li>请求体和响应体不记录明文；确需记录时使用 {@link SensitiveLogMasker}</li>
 * </ul>
 */
public final class SensitiveMasker {

    /** 需要整体打码的敏感键值对，如 password=xxx、token: xxx、"apiKey":"xxx" */
    private static final Pattern KEY_VALUE_PATTERN = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|token|access[_-]?token|refresh[_-]?token|api[_-]?key|authorization)"
                    + "(\\s*[\"']?\\s*[:=]\\s*[\"']?)([^\"'\\s,;}]+)");

    /** 中国大陆手机号 */
    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)");

    /** 18 位身份证号 */
    private static final Pattern ID_CARD_PATTERN = Pattern.compile(
            "(?<![0-9A-Za-z])(\\d{6})\\d{8}(\\d{3}[0-9Xx])(?![0-9A-Za-z])");

    /** 邮箱 */
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9._%+-])([A-Za-z0-9])[A-Za-z0-9._%+-]*(@[A-Za-z0-9.-]+\\.[A-Za-z]{2,})");

    /** 工具类禁止实例化。 */
    private SensitiveMasker() {
    }

    /**
     * 按类型对单个值脱敏；null 原样返回。
     */
    public static String mask(MaskType type, String value) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        if (type == null) {
            type = MaskType.SECRET;
        }
        return switch (type) {
            case PHONE -> maskPhone(value);
            case EMAIL -> maskEmail(value);
            case ID_CARD -> maskIdCard(value);
            case NAME -> maskName(value);
            case SECRET -> maskSecret(value);
        };
    }

    /**
     * 对自由文本中的敏感信息整体脱敏。
     */
    public static String maskText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = KEY_VALUE_PATTERN.matcher(text).replaceAll("$1$2******");
        masked = ID_CARD_PATTERN.matcher(masked).replaceAll("$1********$2");
        masked = PHONE_PATTERN.matcher(masked).replaceAll("$1****$2");
        masked = EMAIL_PATTERN.matcher(masked).replaceAll("$1***$2");
        return masked;
    }

    /**
     * 手机号脱敏：保留前 3 后 4。
     *
     * @param phone 手机号
     * @return 脱敏结果
     */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isEmpty()) {
            return phone;
        }
        if (phone.length() < 7) {
            return "******";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    /**
     * 邮箱脱敏：保留首字符与域名。
     *
     * @param email 邮箱
     * @return 脱敏结果
     */
    public static String maskEmail(String email) {
        if (email == null || email.isEmpty()) {
            return email;
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return "***";
        }
        return email.charAt(0) + "***" + email.substring(at);
    }

    /**
     * 身份证号脱敏：保留前 6 后 4。
     *
     * @param idCard 身份证号
     * @return 脱敏结果
     */
    public static String maskIdCard(String idCard) {
        if (idCard == null || idCard.isEmpty()) {
            return idCard;
        }
        if (idCard.length() <= 10) {
            return idCard.charAt(0) + "****";
        }
        return idCard.substring(0, 6) + "*".repeat(idCard.length() - 10)
                + idCard.substring(idCard.length() - 4);
    }

    /**
     * 姓名脱敏：保留首字。
     *
     * @param name 姓名
     * @return 脱敏结果
     */
    public static String maskName(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        if (name.length() == 1) {
            return "*";
        }
        return name.charAt(0) + "*".repeat(name.length() - 1);
    }

    /**
     * 密钥/令牌脱敏：短值全部打码，长值保留前 4 后 4。
     *
     * @param secret 敏感值
     * @return 脱敏结果
     */
    public static String maskSecret(String secret) {
        if (secret == null || secret.isEmpty()) {
            return secret;
        }
        if (secret.length() <= 8) {
            return "******";
        }
        return secret.substring(0, 4) + "****" + secret.substring(secret.length() - 4);
    }
}
