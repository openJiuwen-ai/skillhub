package com.openjiuwen.marketplace.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.openjiuwen.common.enums.AssetType;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** 六类资产专属规则。通过枚举策略分派，公共 ZIP/元数据约束由管线只执行一次。 */
@Component
public class AssetPackageRules {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private static final Pattern SECRET_FIELD = Pattern.compile("(?i)password|secret|token|authorization|api[_-]?key|access[_-]?key");
    private final AssetReferenceChecker references;
    private final Map<AssetType, Consumer<PackageInspection>> strategies;

    /** 六类规则显式注册，避免上传、草稿和 Git 各自复制分支。 */
    public AssetPackageRules(AssetReferenceChecker references) {
        this.references = Objects.requireNonNull(references);
        this.strategies = Map.of(AssetType.SKILL, this::skill, AssetType.SWARM_SKILL, this::swarm,
                AssetType.AGENT_PLUGIN, this::plugin, AssetType.AGENT_MCP, this::mcp,
                AssetType.AGENT_TEMPLATE, this::template, AssetType.AGENT_GROUP, this::group);
    }

    /** 在已完成通用安全检查的上下文中执行唯一的类型策略。 */
    void validate(AssetType type, PackageInspection inspection) { strategies.get(type).accept(inspection); }

    /** Skill frontmatter 名称必须与 plugin.yaml 一致，说明必填。 */
    private void skill(PackageInspection p) {
        if (p.root().isEmpty()) {
            SkillFlatPackageFormat.validate(p);
            return;
        }
        p.require(p.name().equals(p.string(p.frontmatter().get("name"), "name")), "SKILL_NAME", "name", "技能名与包名不一致");
        p.string(p.frontmatter().get("description"), "description");
        Object kind = p.frontmatter().get("kind");
        p.require(kind == null || kind.equals("skill") || kind.equals("team-skill") || kind.equals("swarm-skill"),
                "SKILL_KIND", "kind", "技能 kind 不受支持");
    }

    /** 团队技能复用 Skill 约束，并要求至少两个具有唯一 id 的角色。 */
    private void swarm(PackageInspection p) {
        skill(p);
        Object value = p.frontmatter().get("roles");
        p.require(value instanceof List<?> && ((List<?>) value).size() >= 2,
                "SWARM_ROLES", "roles", "团队技能至少包含两个角色");
        Set<String> ids = new HashSet<>();
        for (Object role : (List<?>) value) {
            p.require(role instanceof Map<?, ?>, "SWARM_ROLES", "roles", "角色必须是对象");
            String id = p.string(((Map<?, ?>) role).get("id"), "roles.id");
            p.require(ids.add(id), "SWARM_ROLES", "roles.id", "角色 id 不能重复");
        }
    }

    /** 插件使用 manifest.id 作标识，name 可为显示名，不能携带专家配置。 */
    private void plugin(PackageInspection p) {
        JsonNode manifest = baseManifest(p, "plugin", "id");
        for (String field : List.of("persona", "model", "subagents")) {
            p.require(!manifest.has(field), "PLUGIN_BOUNDARY", field, "插件不能包含专家专属字段");
        }
        p.resources(manifest, "manifest");
    }

    /** 专家清单标识与版本必须一致，persona/model 和所有资源引用均需存在。 */
    private void template(PackageInspection p) {
        JsonNode manifest = baseManifest(p, "agent_template", "name");
        for (String field : List.of("persona", "model")) {
            JsonNode resource = manifest.get(field);
            p.require(resource != null && resource.isObject() && (resource.has("file") || resource.has("dir")),
                    "TEMPLATE_RESOURCE", field, "必须声明专家资源 file 或 dir");
        }
        p.resources(manifest, "manifest");
    }

    /** 专家团只读验证外部专家/技能引用，不插入任何占位资产。 */
    private void group(PackageInspection p) {
        JsonNode manifest = baseManifest(p, "agent_group", "name");
        List<String> agents = p.strings(manifest.get("agents"), "agents", true);
        List<String> skills = p.strings(manifest.get("skills"), "skills", false);
        p.require(Collections.disjoint(agents, skills) && !agents.contains(p.name()) && !skills.contains(p.name()),
                "REFERENCE_DUPLICATE", "agents/skills", "不能自引用或重复引用同一资产名");
        references.check(p.context().publisherId(), agents, skills);
        p.resources(manifest, "manifest");
    }

    /** MCP 连接器校验四种集成形态、引用资源及凭据占位符声明。 */
    private void mcp(PackageInspection p) {
        JsonNode manifest = baseManifest(p, "mcp", "id");
        for (String field : List.of("persona", "model", "subagents", "instruction")) {
            p.require(!manifest.has(field), "MCP_BOUNDARY", field, "连接器不能声明业务人格、模型或专家编排");
        }
        JsonNode integration = manifest.path("integration");
        p.require(integration.isObject(), "MCP_INTEGRATION", "integration", "必须声明集成配置");
        String type = p.string(integration.get("type"), "integration.type");
        p.require(Set.of("stdio-mcp", "remote-mcp", "cli", "skill-only").contains(type),
                "MCP_INTEGRATION", "integration.type", "不支持的集成类型");
        Set<String> placeholders = new HashSet<>();
        if (!type.equals("skill-only")) {
            String file = p.string(integration.get("file"), "integration.file");
            p.reference(file, false, "integration.file");
            JsonNode config = p.parser().json(p.archive(), p.inner() + "/" + file);
            collectPlaceholders(config, placeholders);
            if (type.equals("cli")) validateCli(p, config);
            else validateMcpServers(p, config, type);
        } else {
            JsonNode skills = manifest.get("skills");
            p.require(skills != null && skills.isArray() && !skills.isEmpty(), "MCP_SKILLS", "skills", "skill-only 必须声明技能资源");
        }
        credentials(p, manifest.get("credentials"), placeholders);
        p.resources(manifest, "manifest");
    }

    /** 所有 Agent 清单共享类型、标识和版本一致性检查。 */
    private JsonNode baseManifest(PackageInspection p, String packageType, String identity) {
        JsonNode manifest = p.manifest();
        p.require(packageType.equals(p.string(manifest.get("package_type"), "package_type")),
                "MANIFEST_TYPE", "package_type", "清单类型与 runtime.type 不一致");
        p.require(p.name().equals(p.string(manifest.get(identity), identity)), "MANIFEST_NAME", identity, "清单标识与包名不一致");
        p.require(p.version().equals(p.string(manifest.get("version"), "version")), "MANIFEST_VERSION", "version", "清单版本与包版本不一致");
        return manifest;
    }

    /** 验证服务端配置形状和传输方式，不执行 command，也不向 URL 发请求。 */
    private void validateMcpServers(PackageInspection p, JsonNode config, String type) {
        JsonNode servers = config.path("mcpServers");
        p.require(servers.isObject() && !servers.isEmpty(), "MCP_SERVERS", "mcpServers", "至少配置一个 MCP 服务");
        servers.fields().forEachRemaining(entry -> {
            JsonNode server = entry.getValue();
            p.require(server.isObject(), "MCP_SERVER", "mcpServers", "服务配置必须是对象");
            p.require(!entry.getKey().isBlank(), "MCP_SERVER", "mcpServers", "服务名称不能为空");
            stringMap(p, server.get("env"), "mcpServers.env");
            stringMap(p, server.get("headers"), "mcpServers.headers");
            JsonNode transport = server.get("type");
            p.require(transport == null || (transport.isTextual()
                            && Set.of("", "stdio", "sse", "streamable-http", "streamablehttp", "streamable_http", "http")
                            .contains(transport.textValue().strip().toLowerCase(Locale.ROOT))),
                    "MCP_TRANSPORT", "mcpServers.type", "不支持的传输类型");
            JsonNode timeout = server.get("timeout");
            p.require(timeout == null || (timeout.isNumber() && timeout.doubleValue() > 0),
                    "MCP_TIMEOUT", "mcpServers.timeout", "超时必须为正数毫秒");
            if (type.equals("stdio-mcp")) {
                commandString(p, server.get("command"), "mcpServers.command");
                if (server.has("args")) {
                    p.require(server.get("args").isArray(), "MCP_ARGS", "mcpServers.args", "参数必须是字符串数组");
                    for (JsonNode arg : server.get("args")) {
                        p.require(arg.isTextual() || arg.isNumber() || arg.isBoolean(),
                                "MCP_ARGS", "mcpServers.args", "参数只能包含字符串、数值或布尔值");
                        if (arg.isTextual()) ContentSecurityScanner.checkText(p.inner(), arg.textValue());
                    }
                }
                p.require(!server.has("url"), "MCP_TRANSPORT", "mcpServers.url", "stdio 配置不能混入远程 URL");
            } else {
                String url = p.string(server.get("url"), "mcpServers.url");
                try {
                    URI uri = URI.create(url);
                    p.require(Set.of("http", "https").contains(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null,
                            "MCP_URL", "mcpServers.url", "必须是无内嵌凭据的 HTTP/HTTPS 地址");
                } catch (IllegalArgumentException ex) {
                    throw PackageArchive.invalid("MCP_URL", p.inner(), "mcpServers.url", "远程服务地址非法");
                }
                p.require(!server.has("command"), "MCP_TRANSPORT", "mcpServers.command", "远程配置不能混入本地命令");
            }
        });
    }

    /** CLI 配置使用平台命令结构，版本检测和状态判定必须明确。 */
    private void validateCli(PackageInspection p, JsonNode config) {
        for (String phase : List.of("init", "status")) {
            platformCommands(p, config.path(phase), phase);
        }
        platformCommands(p, config.path("versionCheck").path("command"), "versionCheck.command");
        p.string(config.path("versionCheck").get("minVersion"), "versionCheck.minVersion");
        JsonNode auth = config.get("auth");
        if (auth != null) {
            p.require(auth.isObject() || auth.isArray(), "CLI_AUTH", "auth", "认证步骤必须是对象或数组");
            if (auth.isObject() && auth.has("darwin") && auth.has("linux") && auth.has("win32")) {
                platformCommands(p, auth, "auth");
            } else {
                List<JsonNode> steps = new ArrayList<>();
                if (auth.isArray()) auth.forEach(steps::add); else steps.add(auth);
                for (JsonNode step : steps) {
                    p.require(step.isObject(), "CLI_AUTH", "auth", "认证步骤必须是对象");
                    if (step.has("command")) command(p, step.get("command"), "auth.command");
                    else p.require(step.isEmpty(), "CLI_AUTH", "auth.command", "认证步骤必须声明命令");
                }
            }
        }
        JsonNode regex = config.path("statusMatch");
        JsonNode matching = config.path("statusMatchJson");
        p.require((regex.isTextual() && !regex.textValue().isBlank()) || (matching.isObject() && !matching.isEmpty()),
                "CLI_STATUS", "statusMatch", "必须声明状态匹配规则");
    }

    /** 平台命令必须覆盖设计约定的三个运行环境。 */
    private void platformCommands(PackageInspection p, JsonNode node, String field) {
        p.require(node.isObject(), "CLI_CONFIG", field, "必须声明平台命令对象");
        for (String platform : List.of("darwin", "linux", "win32")) commandString(p, node.get(platform), field + "." + platform);
    }

    /** 单个认证步骤既可使用统一字符串，也可使用平台命令对象。 */
    private void command(PackageInspection p, JsonNode node, String field) {
        if (node != null && node.isTextual()) commandString(p, node, field);
        else platformCommands(p, node == null ? com.fasterxml.jackson.databind.node.MissingNode.getInstance() : node, field);
    }

    /** 命令只做格式与静态安全校验，禁止含控制字符，不尝试执行。 */
    private void commandString(PackageInspection p, JsonNode node, String field) {
        String text = p.string(node, field);
        p.require(text.chars().noneMatch(c -> c < 32 || c == 127), "CLI_COMMAND", field, "命令不能包含控制字符");
        ContentSecurityScanner.checkText(p.inner(), text);
    }

    /** 环境变量和请求头必须为字符串映射，敏感键只能填占位符。 */
    private void stringMap(PackageInspection p, JsonNode node, String field) {
        if (node == null) return;
        p.require(node.isObject(), "MCP_CONFIG", field, "必须为字符串映射");
        node.fields().forEachRemaining(entry -> {
            JsonNode value = entry.getValue();
            p.require(!entry.getKey().isBlank() && value.isTextual(), "MCP_CONFIG", field, "键和值必须为字符串");
            if (SECRET_FIELD.matcher(entry.getKey()).find()) {
                p.require(value.textValue().isBlank() || PLACEHOLDER.matcher(value.textValue()).find(),
                        "CONTENT_CREDENTIAL", field, "敏感配置必须使用环境变量占位符");
            }
        });
    }

    /** token 凭据只允许 schema 占位符声明，不能携带 value/default/defaultValue。 */
    private void credentials(PackageInspection p, JsonNode credentials, Set<String> placeholders) {
        Set<String> fields = new HashSet<>();
        String type = "";
        if (credentials != null) {
            p.require(credentials.isObject(), "CREDENTIAL_SCHEMA", "credentials", "凭据必须是对象");
            type = p.string(credentials.get("type"), "credentials.type");
            if (type.equals("token")) {
                String file = p.string(credentials.get("file"), "credentials.file");
                p.reference(file, false, "credentials.file");
                JsonNode schema = p.parser().json(p.archive(), p.inner() + "/" + file).path("fields");
                p.require(schema.isArray(), "CREDENTIAL_SCHEMA", "fields", "凭据 schema 必须声明 fields 数组");
                for (JsonNode field : schema) {
                    String key = p.string(field.get("key"), "fields.key");
                    p.require(key.matches("[A-Za-z_][A-Za-z0-9_]*") && fields.add(key),
                            "CREDENTIAL_SCHEMA", "fields.key", "凭据占位符名称非法或重复");
                    for (String forbidden : List.of("value", "default", "defaultValue")) {
                        JsonNode value = field.get(forbidden);
                        p.require(value == null || value.isNull() || (value.isTextual() && value.textValue().isEmpty()),
                                "CREDENTIAL_VALUE", "fields." + forbidden, "凭据 schema 不能携带实际值");
                    }
                }
            } else {
                p.require(!credentials.has("file"), "CREDENTIAL_SCHEMA", "credentials.file", "只有 token 类型可以声明 schema 文件");
            }
        }
        p.require(type.equals("cli-oauth") || fields.containsAll(placeholders),
                "CREDENTIAL_PLACEHOLDER", "credentials", "集成配置使用的环境变量未在凭据 schema 中声明");
    }

    /** 从配置字符串值中收集环境变量名，不输出变量值。 */
    private void collectPlaceholders(JsonNode node, Set<String> names) {
        if (node.isTextual()) {
            var matcher = PLACEHOLDER.matcher(node.textValue());
            while (matcher.find()) names.add(matcher.group(1));
        } else if (node.isContainerNode()) {
            for (JsonNode child : node) collectPlaceholders(child, names);
        }
    }
}
