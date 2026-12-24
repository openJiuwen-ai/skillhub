package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.storage.StorageService;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import com.openjiuwen.marketplace.review.engine.BuiltInCodeScanner;
import com.openjiuwen.marketplace.review.engine.ReviewTarget;
import com.openjiuwen.marketplace.service.MarketAssetFilesService;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 使用用户原始ZIP夹具验证平铺Skill、旧格式拒绝、脚本静态声明及索引/审核读取，不执行包内代码。 */
class SkillFlatPackageFormatTest {
    private final PackageValidationProperties limits = new PackageValidationProperties();
    private final ValidationPipeline pipeline = new ValidationPipeline(limits, new AssetPackageRules((publisher, agents, skills) -> { }));
    private final ValidatedAssetPackageSummaryReader summaries = new ValidatedAssetPackageSummaryReader(limits);

    /** 原始附件复制为测试资源，保留ZIP字节和文件名与内容版本不一致的真实情况。 */
    private byte[] sample() throws Exception {
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/packages/text-stats_1.0.1.zip"))) {
            return input.readAllBytes();
        }
    }

    /** 仅在内存修改测试归档，正式上传不重打包或自动转换旧格式。 */
    private Map<String, byte[]> entries() throws Exception {
        var files = new LinkedHashMap<String, byte[]>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(sample()))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) if (!entry.isDirectory()) files.put(entry.getName(), zip.readAllBytes());
        }
        return files;
    }

    /** 同时用于原始ZIP与索引读取完整性校验，不能根据文件名拼造指纹或版本。 */
    private String hash(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }

    /** 精确定位原始文本中的声明，防止测试替换未生效却错误通过。 */
    private void replace(Map<String, byte[]> files, String path, String from, String to) {
        String text = new String(files.get(path), StandardCharsets.UTF_8); assertThat(text).contains(from);
        files.put(path, text.replace(from, to).getBytes(StandardCharsets.UTF_8));
    }

    /** 对业务错误码和具体规则定位断言，禁止将布局错误降级为系统异常或成功空包。 */
    private void rejects(Map<String, byte[]> files, String rule) throws Exception {
        byte[] bytes = PackageTestData.zip(files);
        assertThatThrownBy(() -> pipeline.validate(new ByteArrayInputStream(bytes), "package.zip", PackageValidationContext.empty()))
                .isInstanceOfSatisfying(PackageValidationException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(10014); assertThat(ex.getIssue().rule()).isEqualTo(rule);
                });
    }

    /** 真实附件直接通过，不修改原字节；版本取配置1.0.0，不从文件名1.0.1推断。 */
    @Test void validatesOriginalSampleAndPreservesArchiveFingerprint() throws Exception {
        byte[] bytes = sample();
        try (var validated = pipeline.validate(new ByteArrayInputStream(bytes), "text-stats_1.0.1.zip", PackageValidationContext.empty())) {
            var result = validated.result();
            assertThat(result.assetType()).isEqualTo(AssetType.SKILL); assertThat(result.name()).isEqualTo("text-stats");
            assertThat(result.displayName()).isEqualTo("文本统计"); assertThat(result.version()).isEqualTo("1.0.0");
            assertThat(result.author()).isEqualTo("jgk"); assertThat(result.tags()).containsExactly("text", "统计", "demo");
            assertThat(result.fileSize()).isEqualTo(bytes.length); assertThat(result.artifactSha256()).isEqualTo(hash(bytes));
            assertThat(result.files()).extracting(PackageFileInfo::path).containsExactly("SKILL.md", "plugin.yaml", "scripts/run.py");
            try (var script = validated.openFile("scripts/run.py")) { assertThat(script.readAllBytes()).isEqualTo(entries().get("scripts/run.py")); }
        }
    }

    /** 旧双层包和额外包裹文件夹均不能作为普通Skill；新规则没有兼容或自动转换分支。 */
    @Test void rejectsLegacyAndWrappedSkills() throws Exception {
        byte[] legacy = PackageTestData.legacySample("skill-sql-reviewer");
        assertThatThrownBy(() -> pipeline.validate(new ByteArrayInputStream(legacy), "old.zip", PackageValidationContext.empty()))
                .isInstanceOf(PackageValidationException.class);
        var wrapped = new LinkedHashMap<String, byte[]>(); entries().forEach((path, bytes) -> wrapped.put("text-stats/" + path, bytes));
        assertThatThrownBy(() -> pipeline.validate(new ByteArrayInputStream(PackageTestData.zip(wrapped)), "wrapped.zip", PackageValidationContext.empty()))
                .isInstanceOf(PackageValidationException.class);
    }

    /** 新旧混合或多个主说明、主配置均拒绝，不能凭根目录优先而忽略歧义。 */
    @Test void rejectsMixedAndDuplicateEntrypoints() throws Exception {
        for (String extra : List.of("old/plugin.yaml", "old/SKILL.md", "plugin.yml")) {
            var files = entries(); files.put(extra, files.get(extra.endsWith("SKILL.md") ? "SKILL.md" : "plugin.yaml"));
            rejects(files, "PACKAGE_ROOT");
        }
    }

    /** 名称和版本声明必须匹配，头部版本是显式声明时才参与一致性校验。 */
    @Test void validatesSkillHeaderNameAndVersion() throws Exception {
        var files = entries(); replace(files, "SKILL.md", "version: 1.0.0", "version: 1.0.1"); rejects(files, "SKILL_VERSION");
        files = entries(); replace(files, "SKILL.md", "name: text-stats", "name: other"); rejects(files, "SKILL_NAME");
    }

    /** 入口文件须存在、是文件且路径安全；不执行声明的Python入口。 */
    @Test void validatesScriptEntryAndTraversal() throws Exception {
        var files = entries(); replace(files, "plugin.yaml", "entry: scripts/run.py", "entry: scripts/missing.py"); rejects(files, "REFERENCE_MISSING");
        files = entries(); replace(files, "plugin.yaml", "entry: scripts/run.py", "entry: ../run.py"); rejects(files, "ZIP_PATH");
        files = entries(); replace(files, "plugin.yaml", "entry: scripts/run.py", "entry: scripts"); rejects(files, "REFERENCE_MISSING");
        files = entries(); replace(files, "plugin.yaml", "entry: scripts/run.py", "entry: 1"); rejects(files, "FIELD_REQUIRED");
    }

    /** 参数名、类型、必填编码和对象结构都有明确约束；示例中的字符串1/0已由原附件正例覆盖。 */
    @Test void rejectsInvalidInputParameters() throws Exception {
        var files = entries(); replace(files, "plugin.yaml", "name: includePreview", "name: text"); rejects(files, "SKILL_INPUT_NAME");
        files = entries(); replace(files, "plugin.yaml", "type: Boolean", "type: Unknown"); rejects(files, "SKILL_INPUT_TYPE");
        files = entries(); replace(files, "plugin.yaml", "required: \"1\"", "required: \"yes\""); rejects(files, "SKILL_INPUT_REQUIRED");
        files = entries(); replace(files, "plugin.yaml", "name: includePreview", "name: invalid-name"); rejects(files, "SKILL_INPUT_NAME");
    }

    /** 索引读取直接支持平铺包，无manifest返回空摘要；可选根manifest只提供summary。 */
    @Test void indexReaderUsesFlatLayoutAndOptionalSummary() throws Exception {
        byte[] original = sample();
        assertThat(summaries.read(new ByteArrayInputStream(original), "text-stats", original.length, hash(original))).isEmpty();
        var files = entries(); files.put("manifest.json", "{\"summary\":\"文本统计摘要\"}".getBytes(StandardCharsets.UTF_8));
        byte[] bytes = PackageTestData.zip(files);
        assertThat(summaries.read(new ByteArrayInputStream(bytes), "text-stats", bytes.length, hash(bytes))).isEqualTo("文本统计摘要");
    }

    /** 索引路径也拒绝旧Skill、错误预期名称和损坏指纹，不把失败当作没有摘要。 */
    @Test void indexReaderRejectsLegacyAndBadIdentity() throws Exception {
        byte[] legacy = PackageTestData.legacySample("skill-sql-reviewer");
        assertThatThrownBy(() -> summaries.read(new ByteArrayInputStream(legacy), "skill-sql-reviewer", legacy.length, hash(legacy)))
                .isInstanceOf(PackageValidationException.class);
        byte[] bytes = sample();
        assertThatThrownBy(() -> summaries.read(new ByteArrayInputStream(bytes), "other", bytes.length, hash(bytes))).isInstanceOf(PackageValidationException.class);
        assertThatThrownBy(() -> summaries.read(new ByteArrayInputStream(bytes), "text-stats", bytes.length, "0".repeat(64))).isInstanceOf(PackageValidationException.class);
    }

    /** 审核读取真实平铺包并核对文件指纹，旧库文件清单不能绕过统一检查引擎。 */
    @Test void builtInReviewAcceptsFlatAndRejectsLegacyFileLists() throws Exception {
        var files = mock(MarketAssetFilesService.class);
        var versions = mock(MarketAssetVersionsService.class);
        var assets = mock(MarketAssetsService.class);
        var storage = mock(StorageService.class);
        var engine = new PackageInspectionEngine(limits, new AssetPackageRules((publisher, agents, skills) -> { }));
        var scanner = new BuiltInCodeScanner(files, versions, assets, engine, storage);
        byte[] bytes = sample();
        String key = "pkg/a/1.0.0/package.zip";
        given(assets.getById("a")).willReturn(MarketAssets.builder().assetId("a").name("text-stats")
                .assetType("skill").publisherId("publisher").build());
        given(versions.getById("v")).willReturn(MarketAssetVersions.builder().versionId("v").assetId("a")
                .version("1.0.0").filePath(key).fileSize((long) bytes.length).artifactSha256(hash(bytes)).build());
        List<MarketAssetFiles> rows;
        try (var validated = engine.validate(new ByteArrayInputStream(bytes), "package.zip", PackageValidationContext.empty())) {
            rows = validated.result().files().stream().map(info -> MarketAssetFiles.builder()
                    .fileId("f-" + info.path()).versionId("v").path(info.path()).fileSize(Long.toString(info.fileSize()))
                    .fileSha256(info.fileSha256()).contentType(info.contentType()).isIcon(info.isIcon() ? 1 : 0).build()).toList();
        }
        given(files.list(org.mockito.ArgumentMatchers.<Wrapper<MarketAssetFiles>>any())).willReturn(rows);
        given(storage.open(key, null)).willAnswer(call -> new ByteArrayInputStream(bytes));
        var target = new ReviewTarget("a", "v", "1.0.0", key, "skill");
        assertThat(scanner.scan(target).success()).isTrue();
        given(files.list(org.mockito.ArgumentMatchers.<Wrapper<MarketAssetFiles>>any())).willReturn(List.of(file("plugin.yaml"), file("text-stats/SKILL.md")));
        assertThat(scanner.scan(target).success()).isFalse();
        given(files.list(org.mockito.ArgumentMatchers.<Wrapper<MarketAssetFiles>>any())).willReturn(List.of(file("plugin.yml"), file("SKILL.md")));
        assertThat(scanner.scan(target).success()).isFalse();
    }

    /** 仅用于格式拒绝分支的文件清单，不替代真实存储包与指纹的正例校验。 */
    private MarketAssetFiles file(String path) { return MarketAssetFiles.builder().path(path).fileSize("10").versionId("v").build(); }
}
