package com.openjiuwen.marketplace.review.engine;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 外部扫描服务地址校验器：协议、主机白名单以及 SSRF 地址防护。
 *
 * <p>保存配置时校验 URL 格式和主机字面地址；真正请求前再次解析域名并检查所有解析结果，
 * 默认禁止回环、链路本地、组播、未指定地址和私网地址，避免应用服务器被用作访问内网的跳板。
 * 若内部扫描服务确实部署在私网，可通过 {@code skillhub.review.scan.allow-private-network=true}
 * 显式放开私网（回环、链路本地和云元数据地址仍禁止）。
 */
@Component
public class ScanEndpointUrlValidator {

    /** 回环、元数据等本地主机名 */
    private static final List<String> BLOCKED_HOST_NAMES = List.of(
            "localhost", "localhost.localdomain", "ip6-localhost");

    /** 是否允许 HTTP，未开启时仅允许 HTTPS */
    private final boolean allowHttp;

    /** 是否允许私网地址（回环和链路本地始终禁止） */
    private final boolean allowPrivateNetwork;

    /** 主机白名单，空表示不启用白名单，仅做地址安全校验 */
    private final List<String> allowedHosts;

    /**
     * 构造扫描服务地址校验器。
     *
     * @param allowHttp           是否允许 HTTP
     * @param allowPrivateNetwork 是否允许私网地址
     * @param allowedHosts        主机白名单，逗号分隔
     */
    public ScanEndpointUrlValidator(
            @Value("${skillhub.review.scan.allow-http:false}") boolean allowHttp,
            @Value("${skillhub.review.scan.allow-private-network:false}") boolean allowPrivateNetwork,
            @Value("${skillhub.review.scan.allowed-hosts:}") String allowedHosts) {
        this.allowHttp = allowHttp;
        this.allowPrivateNetwork = allowPrivateNetwork;
        this.allowedHosts = new ArrayList<>();
        if (allowedHosts != null) {
            for (String item : allowedHosts.split(",")) {
                String normalized = item.trim().toLowerCase(Locale.ROOT);
                if (!normalized.isEmpty()) {
                    this.allowedHosts.add(normalized);
                }
            }
        }
    }

    /**
     * 保存配置时校验 URL，不做 DNS 解析；域名在真实请求前会再次解析并校验地址。
     *
     * @param url 服务地址
     * @return 解析后的 URI
     * @throws IllegalArgumentException 地址格式或地址安全校验失败
     */
    public URI validate(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("请输入服务地址");
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("服务地址格式不正确，请输入完整的服务地址");
        }
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme)
                && !(allowHttp && "http".equalsIgnoreCase(scheme))) {
            throw new IllegalArgumentException(allowHttp
                    ? "服务地址仅支持 HTTP 或 HTTPS，请检查地址格式"
                    : "扫描服务地址必须为 HTTPS，如需使用 HTTP 请联系管理员开启开关");
        }
        if (uri.getUserInfo() != null) {
            throw new IllegalArgumentException("扫描服务地址不能包含用户名或密码");
        }
        String rawHost = uri.getHost();
        String host = normalizeHost(rawHost);
        if (host == null) {
            throw new IllegalArgumentException("服务地址格式不正确，请输入完整的服务地址");
        }
        if (BLOCKED_HOST_NAMES.contains(host)) {
            throw new IllegalArgumentException("扫描服务地址不允许指向本机地址");
        }
        if (!allowedHosts.isEmpty() && !matchesAllowedHost(host)) {
            throw new IllegalArgumentException("扫描服务地址不在允许访问的主机白名单内");
        }
        if (isIpLiteral(host)) {
            try {
                checkAddress(InetAddress.getByName(host));
            } catch (UnknownHostException ex) {
                throw new IllegalArgumentException("扫描服务地址的 IP 格式不正确");
            }
        }
        return uri;
    }

    /**
     * 实际请求前校验 URL，并解析域名检查所有目标 IP，防止 DNS 解析到内网或云元数据地址。
     *
     * @param url 服务地址
     * @return 解析后的 URI
     * @throws IllegalArgumentException 地址格式或地址安全校验失败
     */
    public URI validateForRequest(String url) {
        URI uri = validate(url);
        String host = normalizeHost(uri.getHost());
        if (host == null) {
            throw new IllegalArgumentException("服务地址格式不正确，请输入完整的服务地址");
        }
        if (isIpLiteral(host)) {
            return uri;
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                checkAddress(address);
            }
        } catch (UnknownHostException ex) {
            throw new IllegalArgumentException("扫描服务地址无法解析: " + host);
        }
        return uri;
    }

    /**
     * 校验目标地址。
     *
     * @param address 已解析地址
     * @throws IllegalArgumentException 命中禁止访问的地址
     */
    private void checkAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()) {
            throw new IllegalArgumentException("扫描服务地址不允许指向本机、链路本地或组播地址");
        }
        if (!allowPrivateNetwork && (address.isSiteLocalAddress() || isIpv6UniqueLocal(address))) {
            throw new IllegalArgumentException("扫描服务地址不允许指向私网地址，如需使用请显式开启 allow-private-network");
        }
    }

    /**
     * 判断 IPv6 唯一本地地址（fc00::/7）。
     *
     * @param address 地址
     * @return 是 IPv6 ULA 返回 true
     */
    private boolean isIpv6UniqueLocal(InetAddress address) {
        byte[] bytes = address.getAddress();
        return bytes.length == 16 && (bytes[0] & 0xFE) == 0xFC;
    }

    /**
     * 判断 host 是否为 IP 字面量。
     *
     * @param host 已标准化 host
     * @return IPv4/IPv6 字面量返回 true
     */
    private boolean isIpLiteral(String host) {
        return host.contains(":") || host.matches("^\\d{1,3}(\\.\\d{1,3}){3}$");
    }

    /**
     * 标准化 URI host：小写并移除 IPv6 方括号，过滤尾部点。
     *
     * @param rawHost 原始 host
     * @return 标准化 host，空返回 null
     */
    private String normalizeHost(String rawHost) {
        if (rawHost == null || rawHost.isBlank()) {
            return null;
        }
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host.isEmpty() ? null : host;
    }

    /**
     * 判断主机是否命中白名单，支持精确域名、子域名及 *.example.com 通配写法。
     *
     * @param host 已标准化 host
     * @return 命中返回 true
     */
    private boolean matchesAllowedHost(String host) {
        for (String pattern : allowedHosts) {
            if (pattern.startsWith("*.")) {
                String suffix = pattern.substring(1);
                if (host.endsWith(suffix)) {
                    return true;
                }
            } else if (host.equals(pattern) || host.endsWith("." + pattern)) {
                return true;
            }
        }
        return false;
    }
}
