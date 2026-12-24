package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.enums.AssetType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证上传与审核可直接复用同一公共包检查引擎。 */
class PackageInspectionEngineTest {
    private final PackageValidationProperties limits = new PackageValidationProperties();
    private final PackageInspectionEngine engine = new PackageInspectionEngine(limits,
            new AssetPackageRules((publisher, agents, skills) -> { }));

    @Test
    @DisplayName("公共引擎可直接校验完整包并读取包内文件")
    void inspectsPackageDirectly() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        try (var validated = engine.validate(new ByteArrayInputStream(bytes), "package.zip", PackageValidationContext.empty())) {
            assertThat(validated.result().assetType()).isEqualTo(AssetType.SKILL);
            assertThat(validated.result().name()).isEqualTo("skill-sql-reviewer");
            try (var input = validated.openFile("plugin.yaml")) {
                assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).contains("skill-sql-reviewer");
            }
        }
    }

    @Test
    @DisplayName("公共引擎保留统一的规则编号和定位信息")
    void keepsUnifiedValidationIssue() throws Exception {
        byte[] bytes = PackageTestData.zip(Map.of("root/file.txt", "content".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> engine.validate(new ByteArrayInputStream(bytes), "package.zip", PackageValidationContext.empty()))
                .isInstanceOfSatisfying(PackageValidationException.class,
                        ex -> assertThat(ex.getIssue().rule()).isEqualTo("PACKAGE_ROOT"));
    }
}
