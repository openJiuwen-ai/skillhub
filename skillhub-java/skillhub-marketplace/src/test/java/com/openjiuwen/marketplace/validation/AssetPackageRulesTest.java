package com.openjiuwen.marketplace.validation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

/** 类型规则与受限解析边界的定点回归，确保失败定位到业务规则。 */
class AssetPackageRulesTest {
    private final PackageValidationProperties limits = new PackageValidationProperties();
    private final ValidationPipeline pipeline = new ValidationPipeline(limits, new AssetPackageRules((publisher, agents, skills) -> { }));

    /** 调用真实管线，不通过模拟解析结果绕过通用安全规则。 */
    private void rejects(byte[] bytes, String rule) {
        assertThatThrownBy(() -> pipeline.validate(new ByteArrayInputStream(bytes), "package.zip", PackageValidationContext.empty()))
                .isInstanceOfSatisfying(PackageValidationException.class, ex -> assertThat(ex.getIssue().rule()).isEqualTo(rule));
    }

    /** 给有效 MCP 样例加上占位符与凭据 schema，避免测试错误结构掩盖目标规则。 */
    private Map<String, byte[]> tokenMcp() throws Exception {
        var files = PackageTestData.entries("agent-mcp-weather");
        String root = "agent-mcp-weather/agent-mcp-weather/";
        String manifest = new String(files.get(root + "manifest.json"), StandardCharsets.UTF_8)
                .replace("\"skills\": []", "\"credentials\": {\"type\":\"token\",\"file\":\"credentials.json\"}, \"skills\": []");
        files.put(root + "manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
        files.put(root + "mcp.json", "{\"mcpServers\":{\"weather\":{\"url\":\"https://example.com/mcp\",\"headers\":{\"Authorization\":\"Bearer ${WEATHER_TOKEN}\"}}}}".getBytes(StandardCharsets.UTF_8));
        files.put(root + "credentials.json", "{\"fields\":[{\"key\":\"WEATHER_TOKEN\",\"label\":\"令牌\"}]}".getBytes(StandardCharsets.UTF_8));
        return files;
    }

    @Test @DisplayName("合法MCP凭据仅声明占位符，默认值及缺失声明均拒绝")
    void validatesCredentialSchema() throws Exception {
        var files = tokenMcp();
        try (var validated = pipeline.validate(new ByteArrayInputStream(PackageTestData.zip(files)), "package.zip", PackageValidationContext.empty())) {
            assertThat(validated.result().name()).isEqualTo("agent-mcp-weather");
        }
        String schema = "agent-mcp-weather/agent-mcp-weather/credentials.json";
        files.put(schema, "{\"fields\":[{\"key\":\"WEATHER_TOKEN\",\"defaultValue\":\"sensitive-value\"}]}".getBytes(StandardCharsets.UTF_8));
        rejects(PackageTestData.zip(files), "CREDENTIAL_VALUE");
        files.put(schema, "{\"fields\":[]}".getBytes(StandardCharsets.UTF_8));
        rejects(PackageTestData.zip(files), "CREDENTIAL_PLACEHOLDER");
    }

    @Test @DisplayName("MCP传输类型与集成配置不能互相混用")
    void validatesIntegrationType() throws Exception {
        rejects(PackageTestData.replace("agent-mcp-weather", "manifest.json", "remote-mcp", "unknown"), "MCP_INTEGRATION");
        rejects(PackageTestData.replace("agent-mcp-weather", "manifest.json", "remote-mcp", "stdio-mcp"), "FIELD_REQUIRED");
        rejects(PackageTestData.replace("agent-mcp-weather", "mcp.json", "https://mcp.example.com/weather", "file:///etc/passwd"), "MCP_URL");
    }

    @Test @DisplayName("stdio、CLI和skill-only集成均按各自配置契约通过")
    void supportsOtherIntegrationTypes() throws Exception {
        String root = "agent-mcp-weather/agent-mcp-weather/";
        for (String type : List.of("stdio-mcp", "cli", "skill-only")) {
            var files = PackageTestData.entries("agent-mcp-weather");
            String manifest = new String(files.get(root + "manifest.json"), StandardCharsets.UTF_8).replace("remote-mcp", type);
            String config = "{\"mcpServers\":{\"weather\":{\"command\":\"weather-cli\",\"args\":[\"--verbose\",\"--verbose\",1,true],\"type\":\"stdio\"}}}";
            if (type.equals("cli")) {
                String commands = "{\"darwin\":\"weather status\",\"linux\":\"weather status\",\"win32\":\"weather status\"}";
                config = "{\"init\":" + commands + ",\"status\":" + commands
                        + ",\"versionCheck\":{\"command\":" + commands + ",\"minVersion\":\"1.0.0\"},\"statusMatch\":\"ready\",\"auth\":[{\"command\":\"weather login\"}]}";
            }
            if (type.equals("skill-only")) {
                manifest = manifest.replace("\"skills\": []", "\"skills\": [{\"dir\":\"skills/weather\"}]");
                files.put(root + "skills/weather/SKILL.md", "# weather".getBytes(StandardCharsets.UTF_8));
            }
            files.put(root + "manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
            files.put(root + "mcp.json", config.getBytes(StandardCharsets.UTF_8));
            try (var validated = pipeline.validate(new ByteArrayInputStream(PackageTestData.zip(files)), "package.zip", PackageValidationContext.empty())) {
                assertThat(validated.result().name()).isEqualTo("agent-mcp-weather");
            }
        }
    }

    @Test @DisplayName("MCP明文Bearer凭据及转义后的危险命令仍被识别")
    void rejectsDecodedDangerousCommand() throws Exception {
        var files = tokenMcp();
        String root = "agent-mcp-weather/agent-mcp-weather/";
        files.put(root + "mcp.json", "{\"mcpServers\":{\"weather\":{\"url\":\"https://example.com\",\"headers\":{\"Authorization\":\"Bearer actual-credential\"}}}}".getBytes(StandardCharsets.UTF_8));
        rejects(PackageTestData.zip(files), "CONTENT_CREDENTIAL");
        String manifest = new String(files.get(root + "manifest.json"), StandardCharsets.UTF_8).replace("remote-mcp", "stdio-mcp");
        files.put(root + "manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
        String escapedRm = "\\" + "u0072\\" + "u006d";
        files.put(root + "mcp.json", ("{\"mcpServers\":{\"weather\":{\"command\":\"" + escapedRm + " -rf /\"}}}").getBytes(StandardCharsets.UTF_8));
        rejects(PackageTestData.zip(files), "CONTENT_COMMAND");
    }

    @Test @DisplayName("团队角色唯一且至少两个，普通技能不能伪装多角色")
    void validatesSwarmRoles() throws Exception {
        rejects(PackageTestData.replace("swarmskill-sales-team", "SKILL.md", "id: analyst", "id: leader"), "SWARM_ROLES");
        rejects(PackageTestData.replace("swarmskill-sales-team", "SKILL.md", "kind: team-skill", "kind: skill"), "SKILL_KIND");
    }

    @Test @DisplayName("专家资源缺失、专家团重复及不存在引用均拒绝")
    void validatesAgentResources() throws Exception {
        rejects(PackageTestData.replace("agent-template-reviewer", "manifest.json", "persona", "missing-persona"), "TEMPLATE_RESOURCE");
        rejects(PackageTestData.replace("agent-group-data-quality", "manifest.json", "sampling-expert", "rule-expert"), "REFERENCE_DUPLICATE");
        var strict = new ValidationPipeline(limits, new AssetPackageRules((publisher, agents, skills) -> {
            throw new PackageValidationException("ASSET_REFERENCE", "manifest.json", "agents", "引用的资产不存在");
        }));
        byte[] bytes = PackageTestData.sample("agent-group-data-quality");
        assertThatThrownBy(() -> strict.validate(new ByteArrayInputStream(bytes), "package.zip", PackageValidationContext.empty()))
                .isInstanceOf(PackageValidationException.class).hasMessageContaining("ASSET_REFERENCE");
    }

    @Test @DisplayName("版本必须是三段数字，Skill头部名称必须匹配")
    void validatesMetadata() throws Exception {
        rejects(PackageTestData.replace("skill-sql-reviewer", "plugin.yaml", "1.0.0", "1.0.0-beta"), "PACKAGE_VERSION");
        rejects(PackageTestData.replace("skill-sql-reviewer", "SKILL.md", "name: skill-sql-reviewer", "name: other"), "SKILL_NAME");
    }

    @Test @DisplayName("配置大小、节点数量、深度和frontmatter大小分别受限")
    void boundsParserResources() throws Exception {
        byte[] sample = PackageTestData.sample("skill-sql-reviewer");
        limits.setMaxConfigBytes(10);
        rejects(sample, "CONFIG_SIZE");
        limits.setMaxConfigBytes(1048576);
        limits.setMaxYamlNodes(2);
        rejects(sample, "YAML_LIMIT");
        limits.setMaxYamlNodes(10000);
        limits.setMaxDepth(1);
        rejects(sample, "YAML_SYNTAX");
        limits.setMaxDepth(50);
        limits.setMaxFrontmatterBytes(10);
        rejects(sample, "FRONTMATTER");
    }

    @Test @DisplayName("宏、双扩展和凭据文件不允许进入资产包")
    void rejectsUnsafeFileNames() throws Exception {
        for (String name : List.of("report.xlsm", "readme.pdf.exe", ".env", "id_rsa")) {
            var files = PackageTestData.entries("skill-sql-reviewer");
            files.put("skill-sql-reviewer/" + name, "test".getBytes(StandardCharsets.UTF_8));
            rejects(PackageTestData.zip(files), "CONTENT_FILE");
        }
    }

    @Test @DisplayName("根目录图标可选，有伪造PNG时拒绝")
    void validatesOptionalIcon() throws Exception {
        var files = PackageTestData.entries("skill-sql-reviewer");
        files.put("icon.png", new byte[24]);
        rejects(PackageTestData.zip(files), "ICON_FORMAT");
    }
}
