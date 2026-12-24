package com.openjiuwen.marketplace.validation;

import org.junit.jupiter.api.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import static org.assertj.core.api.Assertions.*;

/** 对象包摘要桥接测试；验证安全归档完整性及只读取可选summary，不执行脚本。 */
class ValidatedAssetPackageSummaryReaderTest {
    private final ValidatedAssetPackageSummaryReader reader = new ValidatedAssetPackageSummaryReader(new PackageValidationProperties());
    /** 生成微型ZIP，真实走中央目录、CRC、路径和摘要校验。 */
    private byte[] zip(String manifest) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            var entries = new LinkedHashMap<String, String>(); entries.put("root/plugin.yaml", "name: sql-helper\nversion: 1.0.0\nruntime:\n  type: agent-plugin\n");
            if (manifest != null) entries.put("root/sql-helper/manifest.json", manifest);
            for (var entry : entries.entrySet()) { zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8)); zip.closeEntry(); }
        }
        return output.toByteArray();
    }
    /** 与数据库约定相同，对整个ZIP字节计算SHA-256。 */
    private String hash(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    @Test @DisplayName("只返回summary，不读取或返回私有配置与脚本内容")
    void readsOnlySummary() throws Exception {
        byte[] bytes = zip("{\"summary\":\"数据库检查\",\"credentials\":{\"password\":\"${TEST_PASSWORD}\"}}");
        assertThat(reader.read(new ByteArrayInputStream(bytes), "sql-helper", bytes.length, hash(bytes))).isEqualTo("数据库检查");
    }
    @Test @DisplayName("没有manifest或summary合法返回空串")
    void missingSummaryIsOptional() throws Exception {
        for (String manifest : Arrays.asList(null, "{}")) { byte[] bytes = zip(manifest);
            assertThat(reader.read(new ByteArrayInputStream(bytes), "sql-helper", bytes.length, hash(bytes))).isEmpty(); }
    }
    @Test @DisplayName("完整性不匹配及非字符串summary拒绝进入模型")
    void rejectsBadIntegrityAndType() throws Exception {
        byte[] bytes = zip("{\"summary\":{\"secret\":\"test\"}}");
        assertThatThrownBy(() -> reader.read(new ByteArrayInputStream(bytes), "sql-helper", bytes.length, "0".repeat(64))).isInstanceOf(PackageValidationException.class);
        assertThatThrownBy(() -> reader.read(new ByteArrayInputStream(bytes), "sql-helper", bytes.length, hash(bytes))).isInstanceOf(PackageValidationException.class);
    }
    @Test @DisplayName("既有内容安全规则仍生效，明文凭据不会因索引构建而放行")
    void rejectsPlainCredentials() throws Exception {
        byte[] bytes = zip("{\"summary\":\"摘要\",\"credentials\":{\"password\":\"fake-test-secret\"}}");
        assertThatThrownBy(() -> reader.read(new ByteArrayInputStream(bytes), "sql-helper", bytes.length, hash(bytes)))
                .isInstanceOf(PackageValidationException.class).hasMessageContaining("CONTENT_CREDENTIAL");
    }
}
