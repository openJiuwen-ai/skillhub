package com.openjiuwen.marketplace.validation;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 有界窗口静态检查，不执行脚本、不访问网络，也不替代审核阶段的语义扫描。 */
final class ContentSecurityScanner {
    private static final Pattern DANGEROUS = Pattern.compile(
            "(?is)(?:rm\\s+(?:-[a-z]*[rf][a-z]*\\s+)+/(?:\\s|$|[;*])|format\\s+[a-z]:|"
                    + "(?:curl|wget)[^\\r\\n]{0,1000}\\|\\s*(?:bash|sh|powershell)|"
                    + "(?:invoke-webrequest|iwr)[^\\r\\n]{0,1000}\\|\\s*(?:iex|invoke-expression))");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)[\\\"']?(?:password|passwd|secret[_-]?key|access[_-]?key|api[_-]?key|"
                    + "client[_-]?secret|access[_-]?token|authorization)[\\\"']?\\s*[:=]\\s*"
                    + "[\\\"']?([^\\s\\\"',;}]{4,})");
    private static final Pattern PRIVATE_KEY = Pattern.compile("-----BEGIN (?:RSA |EC |OPENSSH |DSA |ENCRYPTED )?PRIVATE KEY-----");
    private static final Pattern AUTH_VALUE = Pattern.compile("(?i)[\\\"']?authorization[\\\"']?\\s*[:=]\\s*[\\\"']?(?:Bearer|Basic)\\s+(?!\\$\\{)[A-Za-z0-9+/_.=-]{4,}");
    private final String path;
    private String tail = "";

    /** 文件名规则在读取前检查，双扩展可执行文件、宏和真实凭据文件直接拒绝。 */
    ContentSecurityScanner(String path) {
        this.path = path;
        String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (name.matches(".*\\.(?:docm|xlsm|pptm|xlam|vba|pfx|p12|jks|key)$")
                || name.equals(".env") || name.equals("id_rsa") || name.equals("id_ed25519")
                || name.matches(".*\\.[^.]+\\.(?:exe|com|scr|bat|cmd|ps1)$")) {
            throw PackageArchive.invalid("CONTENT_FILE", path, "file", "禁止宏、凭据文件或伪装的可执行文件");
        }
    }

    /** 保留尾部窗口识别跨缓冲区的危险命令和明文凭据，提示不回显匹配值。 */
    void accept(byte[] bytes, int count) {
        String text = tail + new String(bytes, 0, count, StandardCharsets.ISO_8859_1);
        if (DANGEROUS.matcher(text).find()) {
            throw PackageArchive.invalid("CONTENT_COMMAND", path, "content", "包含高风险破坏命令或下载后执行命令");
        }
        if (PRIVATE_KEY.matcher(text).find() || AUTH_VALUE.matcher(text).find()) {
            throw PackageArchive.invalid("CONTENT_CREDENTIAL", path, "content", "禁止上传私钥或明文认证凭据");
        }
        var matcher = SECRET.matcher(text);
        while (matcher.find()) {
            String value = matcher.group(1);
            if (!value.startsWith("${") && !value.equalsIgnoreCase("null")
                    && !value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")
                    && !value.equals("Bearer") && !value.equals("Basic")) {
                throw PackageArchive.invalid("CONTENT_CREDENTIAL", path, "content", "敏感配置必须使用环境变量占位符");
            }
        }
        tail = text.substring(Math.max(0, text.length() - 2048));
    }

    /** 明确静态检查边界，审核扫描由后续发布服务独立执行。 */
    List<ValidationIssue> warnings() { return List.of(); }

    /** 对解码后的 JSON 命令再检查一次，防止 Unicode 转义绕过原始字节扫描。 */
    static void checkText(String path, String text) {
        var scanner = new ContentSecurityScanner(path);
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        for (int offset = 0; offset < bytes.length; offset += 8192) {
            byte[] chunk = java.util.Arrays.copyOfRange(bytes, offset, Math.min(bytes.length, offset + 8192));
            scanner.accept(chunk, chunk.length);
        }
    }
}
