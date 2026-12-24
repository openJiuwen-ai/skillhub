package com.openjiuwen.iam.oauth;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;

/**
 * redirect_to 白名单校验：仅允许 http + 回环地址。
 *
 * <p>与 Python 工程 {@code _validate_loopback_redirect} 一致：
 * <ul>
 *     <li>仅供本地客户端（RFC 8252 loopback）接收一次性 oauth_session 回跳；</li>
 *     <li>仅接受字面 IP {@code 127.0.0.1} / {@code ::1}，不包含依赖 hosts/DNS 解析的 localhost；</li>
 *     <li>必须做 URL 解析后的精确匹配，禁止字符串前缀判断，避免
 *         {@code http://127.0.0.1.evil.com}、{@code http://127.0.0.1@evil.com} 绕过；</li>
 *     <li>端口不限，但必须带路径。</li>
 * </ul>
 */
public final class OAuthRedirectValidator {

    /** 允许的回环主机（已去掉 IPv6 方括号） */
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "::1");

    /** 工具类禁止实例化。 */
    private OAuthRedirectValidator() {
    }

    /**
     * 校验并规范化 redirect_to。
     *
     * @param raw 原始 redirect_to 参数
     * @return 校验通过后的回跳地址；入参为空或非法时返回 null
     */
    public static String validate(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String candidate = raw.trim();
        if (candidate.isEmpty()) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(candidate);
        } catch (URISyntaxException ex) {
            return null;
        }
        if (!"http".equalsIgnoreCase(uri.getScheme())) {
            return null;
        }
        String rawAuthority = uri.getRawAuthority();
        // 拒绝缺少主机与 userinfo 形态（http://evil.com@127.0.0.1/ 的 hostname 虽为 127.0.0.1，仍视为可疑构造）
        if (rawAuthority == null || rawAuthority.isEmpty() || rawAuthority.indexOf('@') >= 0) {
            return null;
        }
        String host = uri.getHost();
        if (host == null) {
            return null;
        }
        // Java URI 对 IPv6 字面量返回带方括号的 host，去掉后与 Python hostname 口径一致
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (!LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
            return null;
        }
        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.isEmpty()) {
            return null;
        }
        // 与 Python urlunsplit 一致：scheme 归一化为小写 http，保留原有 query 与 fragment
        StringBuilder builder = new StringBuilder("http://").append(rawAuthority).append(rawPath);
        if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
            builder.append('?').append(uri.getRawQuery());
        }
        if (uri.getRawFragment() != null && !uri.getRawFragment().isEmpty()) {
            builder.append('#').append(uri.getRawFragment());
        }
        return builder.toString();
    }
}
