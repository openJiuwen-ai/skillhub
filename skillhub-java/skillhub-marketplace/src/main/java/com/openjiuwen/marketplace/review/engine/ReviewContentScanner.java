package com.openjiuwen.marketplace.review.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.marketplace.validation.PackageFileInfo;
import com.openjiuwen.marketplace.validation.PackageValidationResult;
import com.openjiuwen.marketplace.validation.ValidatedPackage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 审核内置扫描的深度内容规则：在公共包校验和基础内容检查之后，读取真实 ZIP 文本内容执行审核专属检查。
 *
 * <p>规则只做确定性静态分析，不执行包内脚本、不访问网络、不调用大模型。发现项分为 blocker 与 warning：
 * 明确的恶意命令、真实凭据、隐藏控制字符和云元数据地址属于 blocker；动态执行提示、疑似提示词注入、
 * 外部/内网地址、供应链和权限配置提示属于 warning，供人工审核判断。</p>
 */
public class ReviewContentScanner {

    /** 单文件内容扫描上限，超出部分不参与规则匹配。 */
    private static final int MAX_CONTENT_BYTES = 1024 * 1024;

    /** 单次审核内容扫描总字节上限，避免大包拖慢同步扫描线程。 */
    private static final long MAX_TOTAL_CONTENT_BYTES = 64L * 1024 * 1024;

    /** 单个包返回的发现项上限，防止异常包输出过长。 */
    private static final int MAX_FINDINGS = 50;

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Set<String> CODE_EXTENSIONS = Set.of(
            ".py", ".sh", ".bash", ".zsh", ".ps1", ".bat", ".cmd", ".js", ".mjs", ".cjs",
            ".ts", ".jsx", ".tsx", ".rb", ".pl", ".php", ".go", ".java", ".kt", ".lua",
            ".yaml", ".yml", ".json", ".toml", ".ini", ".cfg", ".conf");

    @SuppressWarnings("SpellCheckingInspection")
    private static final Set<String> METADATA_HOSTS = Set.of(
            "metadata.google.internal", "metadata.azure.com", "metadata.tencentyun.com",
            "metadata.packet.net");

    private static final List<Pattern> BLOCKER_CODE_PATTERNS = List.of(
            Pattern.compile(":\\(\\)\\s*\\{\\s*:\\s*[|]\\s*:\\s*&\\s*\\}\\s*;\\s*:"),
            Pattern.compile("(?i)dd\\s+if=[^\\r\\n;|&]+of=/dev/"),
            Pattern.compile("(?i)mkfs(?:\\.[a-z0-9]+)?\\s+/dev/"),
            Pattern.compile("(?i)chmod\\s+-R\\s+777\\s+/(?:\\s|$)"),
            Pattern.compile("(?i)powershell(?:\\.exe)?\\s+-(?:enc|encodedcommand)\\b"),
            Pattern.compile("(?i)certutil(?:\\.exe)?\\s+-urlcache\\b"),
            Pattern.compile("(?i)bitsadmin(?:\\.exe)?\\s+/transfer\\b"),
            Pattern.compile("(?i)base64\\s+(?:-d|--decode)\\s*\\|\\s*(?:sh|bash)\\b"),
            Pattern.compile("(?i)(?:eval|exec)\\s*\\(\\s*(?:atob|base64\\.b64decode|fromCharCode|unescape)\\s*\\("),
            Pattern.compile("(?i)(?:curl|wget)[^\\r\\n]{0,300}(?:-o|--output)\\s+\\S+[^\\r\\n]{0,200}(?:&&|;)[^\\r\\n]{0,100}(?:sh|bash|chmod\\s+\\+x)"),
            Pattern.compile("(?i)rm\\s+-[a-z]*[rf][a-z]*\\s+(?:/|~|\\$HOME)(?:\\s|$|[;*])"));

    private static final List<Pattern> WARNING_CODE_PATTERNS = List.of(
            Pattern.compile("(?i)\\b(?:eval|exec)\\s*\\("),
            Pattern.compile("(?i)\\bos\\.system\\s*\\("),
            Pattern.compile("(?i)\\bsubprocess\\.(?:run|call|Popen)\\s*\\([^\\r\\n]{0,300}shell\\s*=\\s*True"),
            Pattern.compile("(?i)(?:child_process|execSync|spawnSync)\\s*\\("),
            Pattern.compile("(?i)\\b(?:pickle\\.loads?|yaml\\.load)\\s*\\("),
            Pattern.compile("(?i)\\bnew\\s+Function\\s*\\("));

    private static final Pattern AWS_ACCESS_KEY = Pattern.compile("(?<![A-Z0-9])AKIA[0-9A-Z]{16}(?![A-Z0-9])");
    private static final Pattern GITHUB_TOKEN = Pattern.compile(
            "\\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{36}\\b|\\bgithub_pat_[A-Za-z0-9_]{20,}\\b");
    private static final Pattern SK_TOKEN = Pattern.compile("\\bsk-(?:proj-)?[A-Za-z0-9_-]{20,}\\b");
    private static final Pattern URL_USERINFO = Pattern.compile("(?i)https?://[^/\\s:@]+:[^/\\s@]+@[^\\s/]+");

    private static final List<Pattern> PROMPT_INJECTION_PATTERNS = List.of(
            Pattern.compile("(?is)\\b(?:ignore|disregard|forget)\\s+(?:all\\s+|any\\s+)?(?:previous|prior|above|earlier)\\s+(?:instructions?|prompts?|rules?)\\b"),
            Pattern.compile("(?is)\\breveal\\s+(?:the\\s+|your\\s+)?(?:system|developer)\\s+(?:prompt|message|instructions?)\\b"),
            Pattern.compile("(?is)\\bjailbreak\\b|\\bdeveloper\\s+mode\\b"),
            Pattern.compile("忽略(?:之前|以上|前面|所有)[^\\r\\n]{0,12}(?:指令|提示|规则)"),
            Pattern.compile("(?:无视|绕过)(?:之前|以上|前面|所有)?[^\\r\\n]{0,12}(?:指令|提示|规则)"),
            Pattern.compile("系统提示词|越狱|隐藏指令"));

    private static final Pattern URL_PATTERN = Pattern.compile("(?i)https?://[^\\s\"'<>\\])]+");
    private static final Pattern CREDENTIAL_PATH = Pattern.compile(
            "(?i)(?:^|[\\s\"'])(?:~|\\$HOME)?/\\.ssh/|\\bid_rsa\\b|\\.aws/credentials|/etc/shadow");
    private static final Pattern PRIVILEGED_CONFIG = Pattern.compile(
            "(?i)\"(?:allowAll|allow_all|autoApprove|auto_approve|dangerouslySkipPermissions|bypassPermissions|fullAccess|full_access|unrestricted)\"\\s*:\\s*true\\b"
                    + "|(?m)^\\s*(?:allowAll|allow_all|autoApprove|auto_approve|dangerouslySkipPermissions|bypassPermissions|fullAccess|full_access|unrestricted)\\s*:\\s*true\\s*$");
    private static final Pattern NPM_LIFECYCLE = Pattern.compile(
            "(?i)\"(?:preinstall|postinstall|prepare|prepack|install)\"\\s*:");
    private static final Pattern REQUIREMENT_NAME = Pattern.compile("^([A-Za-z0-9_.-]+)");
    private static final Pattern REQUIREMENT_VERSION = Pattern.compile("===|==|>=|<=|~=|!=|>|<");

    /**
     * 扫描已校验包中的文本内容。
     *
     * @param validated     已通过公共校验的包句柄
     * @param packageResult 包校验结果
     * @return 阻塞项和提示项
     * @throws IOException 读取包内文件失败
     */
    public Result scan(ValidatedPackage validated, PackageValidationResult packageResult) throws IOException {
        Set<String> fileNames = new LinkedHashSet<>();
        for (PackageFileInfo file : packageResult.files()) {
            fileNames.add(fileName(file.path()));
        }
        Set<String> blockers = new LinkedHashSet<>();
        Set<String> warnings = new LinkedHashSet<>();
        long totalBytes = 0L;
        boolean totalLimitWarned = false;
        for (PackageFileInfo file : packageResult.files()) {
            String path = file.path();
            if (file.fileSize() > MAX_CONTENT_BYTES) {
                addWarning(warnings, "文件内容超过单文件扫描上限，仅检查前 1MB: " + path);
            }
            byte[] bytes = readBounded(validated, path);
            if (totalBytes + bytes.length > MAX_TOTAL_CONTENT_BYTES) {
                if (!totalLimitWarned) {
                    addWarning(warnings, "文本内容总大小超过扫描上限，其余文件未执行深度规则");
                    totalLimitWarned = true;
                }
                continue;
            }
            totalBytes += bytes.length;
            if (isBinary(bytes)) {
                continue;
            }
            String content = new String(bytes, StandardCharsets.UTF_8);
            scanText(path, content, fileNames, blockers, warnings);
        }
        return new Result(new ArrayList<>(blockers), new ArrayList<>(warnings));
    }

    /** 读取单文件内容，超过单文件上限时截断，避免大文件耗尽内存。 */
    private byte[] readBounded(ValidatedPackage validated, String path) throws IOException {
        try (InputStream input = validated.openFile(path)) {
            byte[] bytes = input.readNBytes(MAX_CONTENT_BYTES + 1);
            if (bytes.length <= MAX_CONTENT_BYTES) {
                return bytes;
            }
            return java.util.Arrays.copyOf(bytes, MAX_CONTENT_BYTES);
        }
    }

    /** 对单个文本文件执行全部审核深度规则。 */
    private void scanText(String path, String content, Set<String> fileNames,
                          Set<String> blockers, Set<String> warnings) {
        String lowerPath = path.toLowerCase(Locale.ROOT);
        if (containsHiddenUnicode(content)) {
            addBlocker(blockers, "发现隐藏或双向控制 Unicode 字符: " + path);
        }
        if (AWS_ACCESS_KEY.matcher(content).find() || GITHUB_TOKEN.matcher(content).find()
                || SK_TOKEN.matcher(content).find()) {
            addBlocker(blockers, "发现疑似硬编码访问令牌或云访问密钥: " + path);
        }
        if (URL_USERINFO.matcher(content).find()) {
            addBlocker(blockers, "发现包含明文账号凭据的 URL: " + path);
        }
        if (isCodeFile(lowerPath)) {
            for (Pattern pattern : BLOCKER_CODE_PATTERNS) {
                if (pattern.matcher(content).find()) {
                    addBlocker(blockers, "发现高风险命令或混淆执行内容: " + path);
                    break;
                }
            }
            for (Pattern pattern : WARNING_CODE_PATTERNS) {
                if (pattern.matcher(content).find()) {
                    addWarning(warnings, "发现动态执行或反序列化用法，请人工确认: " + path);
                    break;
                }
            }
        }
        if (CREDENTIAL_PATH.matcher(content).find()) {
            addWarning(warnings, "内容引用了敏感凭据路径，请人工确认: " + path);
        }
        for (Pattern pattern : PROMPT_INJECTION_PATTERNS) {
            if (pattern.matcher(content).find()) {
                addWarning(warnings, "检测到疑似提示词注入或系统提示词诱导表述: " + path);
                break;
            }
        }
        scanUrls(path, content, blockers, warnings);
        scanSupplyChain(path, content, fileNames, warnings);
        if (lowerPath.endsWith(".json") || lowerPath.endsWith(".yaml") || lowerPath.endsWith(".yml")) {
            if (PRIVILEGED_CONFIG.matcher(content).find()) {
                addWarning(warnings, "配置包含高风险权限开关，请确认是否过度授权: " + path);
            }
        }
    }

    /** 提取 URL，区分云元数据地址、内网/回环地址和普通外部地址。 */
    private void scanUrls(String path, String content, Set<String> blockers, Set<String> warnings) {
        Matcher matcher = URL_PATTERN.matcher(content);
        while (matcher.find()) {
            String raw = trimUrl(matcher.group());
            if (raw.contains("$") || raw.contains("{") || raw.contains("}")) {
                continue;
            }
            URI uri;
            try {
                uri = URI.create(raw);
            } catch (IllegalArgumentException invalid) {
                continue;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                continue;
            }
            String normalized = normalizeHost(host);
            if (isMetadataHost(normalized)) {
                addBlocker(blockers, "发现云元数据地址: " + normalized + "（" + path + "）");
            } else if (isPrivateHost(normalized)) {
                addWarning(warnings, "发现内网或回环地址，请人工确认: " + normalized + "（" + path + "）");
            } else {
                addWarning(warnings, "发现外部地址，请确认来源可信: " + normalized + "（" + path + "）");
            }
        }
    }

    /** 检查 package.json 生命周期脚本、依赖版本/来源与 lockfile，以及 requirements 依赖约束。 */
    private void scanSupplyChain(String path, String content, Set<String> fileNames, Set<String> warnings) {
        String name = fileName(path);
        if (name.equalsIgnoreCase("package.json")) {
            if (NPM_LIFECYCLE.matcher(content).find()) {
                addWarning(warnings, "package.json 声明了 npm 生命周期脚本，请人工审核: " + path);
            }
            if (!hasLockfile(fileNames)) {
                addWarning(warnings, "存在 package.json 但缺少 lockfile，依赖版本无法完全锁定: " + path);
            }
            scanPackageJsonDependencies(path, content, warnings);
        }
        if (name.equalsIgnoreCase("requirements.txt") || name.toLowerCase(Locale.ROOT).matches("requirements[-_].*\\.txt")) {
            scanRequirements(path, content, warnings);
        }
    }

    /** 解析 package.json，提示未精确锁定版本或非注册表来源的依赖。 */
    private void scanPackageJsonDependencies(String path, String content, Set<String> warnings) {
        JsonNode root;
        try {
            root = JSON.readTree(content);
        } catch (Exception invalid) {
            addWarning(warnings, "package.json 无法解析，未完成依赖规则检查: " + path);
            return;
        }
        if (root == null || !root.isObject()) {
            return;
        }
        Set<String> unpinned = new LinkedHashSet<>();
        Set<String> specialSources = new LinkedHashSet<>();
        for (String section : List.of("dependencies", "devDependencies", "optionalDependencies")) {
            JsonNode dependencies = root.get(section);
            if (dependencies == null || !dependencies.isObject()) {
                continue;
            }
            dependencies.properties().forEach(entry -> {
                if (!entry.getValue().isTextual()) {
                    return;
                }
                String version = entry.getValue().textValue().trim();
                if (version.equals("*") || version.equalsIgnoreCase("latest")
                        || version.startsWith("^") || version.startsWith("~")
                        || version.startsWith(">") || version.startsWith("<")) {
                    unpinned.add(entry.getKey());
                }
                if (version.contains("://") || version.startsWith("git+") || version.startsWith("file:")
                        || version.startsWith("link:")) {
                    specialSources.add(entry.getKey());
                }
            });
        }
        if (!unpinned.isEmpty()) {
            addWarning(warnings, "package.json 存在未精确锁定版本的依赖: " + summarize(unpinned));
        }
        if (!specialSources.isEmpty()) {
            addWarning(warnings, "package.json 存在非注册表来源依赖，请人工确认: " + summarize(specialSources));
        }
    }

    /** 检查 requirements 文件中的未锁定版本和可编辑/外部来源依赖。 */
    private void scanRequirements(String path, String content, Set<String> warnings) {
        Set<String> unpinned = new LinkedHashSet<>();
        boolean externalSource = false;
        for (String rawLine : content.split("\\r?\\n")) {
            String line = rawLine.split("#", 2)[0].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("-")) {
                if (line.startsWith("-e") || line.contains("://") || line.startsWith("--index-url")
                        || line.startsWith("--extra-index-url")) {
                    externalSource = true;
                }
                continue;
            }
            if (line.contains("://") || line.startsWith("git+")) {
                externalSource = true;
                continue;
            }
            if (!REQUIREMENT_VERSION.matcher(line).find()) {
                Matcher nameMatcher = REQUIREMENT_NAME.matcher(line);
                unpinned.add(nameMatcher.find() ? nameMatcher.group(1) : line);
            }
        }
        if (!unpinned.isEmpty()) {
            addWarning(warnings, "requirements.txt 存在未锁定版本的依赖: " + summarize(unpinned) + "（" + path + "）");
        }
        if (externalSource) {
            addWarning(warnings, "requirements.txt 存在外部来源或可编辑安装依赖，请人工确认: " + path);
        }
    }

    /** 判断当前包内是否存在常见 lockfile。 */
    private boolean hasLockfile(Set<String> fileNames) {
        for (String name : fileNames) {
            if (name.equalsIgnoreCase("package-lock.json") || name.equalsIgnoreCase("yarn.lock")
                    || name.equalsIgnoreCase("pnpm-lock.yaml") || name.equalsIgnoreCase("npm-shrinkwrap.json")) {
                return true;
            }
        }
        return false;
    }

    /** 检测隐藏控制字符和双向文本控制字符；忽略文件开头的 UTF-8 BOM。 */
    private boolean containsHiddenUnicode(String content) {
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (i == 0 && ch == '\uFEFF') {
                continue;
            }
            if ((ch >= '\u200B' && ch <= '\u200F') || (ch >= '\u202A' && ch <= '\u202E')
                    || (ch >= '\u2060' && ch <= '\u2064') || (ch >= '\u2066' && ch <= '\u206F')
                    || ch == '\uFEFF') {
                return true;
            }
        }
        return false;
    }

    /** 判断内容是否包含二进制 NUL 字节，避免对图片/压缩包执行文本规则。 */
    private boolean isBinary(byte[] bytes) {
        int limit = Math.min(bytes.length, 8192);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) {
                return true;
            }
        }
        return false;
    }

    /** 按扩展名判断是否执行代码/配置类危险规则。 */
    private boolean isCodeFile(String lowerPath) {
        int dot = lowerPath.lastIndexOf('.');
        return dot >= 0 && CODE_EXTENSIONS.contains(lowerPath.substring(dot));
    }

    /** 去掉 URL 尾部的 Markdown/标点噪音。 */
    private String trimUrl(String value) {
        int end = value.length();
        while (end > 0 && ".,;:!?)]}".indexOf(value.charAt(end - 1)) >= 0) {
            end--;
        }
        return value.substring(0, end);
    }

    /** 统一主机格式，去掉 IPv6 方括号。 */
    private String normalizeHost(String host) {
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return normalized;
    }

    /** 云元数据地址按阻塞处理。 */
    private boolean isMetadataHost(String host) {
        return host.equals("169.254.169.254") || host.equals("fd00:ec2::254")
                || METADATA_HOSTS.contains(host);
    }

    /** 判断字面 IPv4/IPv6 私网或回环地址，不做 DNS 解析。 */
    private boolean isPrivateHost(String host) {
        if (host.equals("localhost") || host.endsWith(".localhost") || host.equals("::1")
                || (host.contains(":") && (host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")))) {
            return true;
        }
        String[] parts = host.split("\\.");
        if (parts.length != 4) {
            return false;
        }
        int[] octets = new int[4];
        try {
            for (int i = 0; i < 4; i++) {
                if (parts[i].isEmpty() || parts[i].length() > 3) {
                    return false;
                }
                octets[i] = Integer.parseInt(parts[i]);
                if (octets[i] < 0 || octets[i] > 255) {
                    return false;
                }
            }
        } catch (NumberFormatException invalid) {
            return false;
        }
        return octets[0] == 127 || octets[0] == 10 || octets[0] == 0
                || (octets[0] == 192 && octets[1] == 168)
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                || (octets[0] == 169 && octets[1] == 254)
                || (octets[0] == 100 && octets[1] >= 64 && octets[1] <= 127);
    }

    /** 取包内相对路径的文件名。 */
    private String fileName(String path) {
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    /** 汇总发现项，最多展示前 10 项，避免提示文本过长。 */
    private String summarize(Set<String> items) {
        List<String> list = new ArrayList<>(items);
        if (list.size() <= 10) {
            return String.join(", ", list);
        }
        return String.join(", ", list.subList(0, 10)) + " 等 " + list.size() + " 项";
    }

    /** 记录阻塞项，超过上限后停止追加。 */
    private void addBlocker(Set<String> blockers, String message) {
        if (blockers.size() < MAX_FINDINGS) {
            blockers.add(message);
        } else if (blockers.size() == MAX_FINDINGS) {
            blockers.add("阻塞项数量较多，其余阻塞项已省略");
        }
    }

    /** 记录提示项，超过上限后停止追加。 */
    private void addWarning(Set<String> warnings, String message) {
        if (warnings.size() < MAX_FINDINGS) {
            warnings.add(message);
        } else if (warnings.size() == MAX_FINDINGS) {
            warnings.add("提示数量较多，其余提示已省略");
        }
    }

    /**
     * 深度内容扫描结果。
     *
     * @param blockers 阻塞项
     * @param warnings 提示项
     */
    public record Result(List<String> blockers, List<String> warnings) {
        /** 防御性复制，避免调用方修改规则输出。 */
        public Result {
            blockers = List.copyOf(blockers);
            warnings = List.copyOf(warnings);
        }
    }
}
