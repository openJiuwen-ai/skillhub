package com.openjiuwen.marketplace.review.engine;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.storage.StorageKeyBuilder;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import com.openjiuwen.marketplace.service.MarketAssetFilesService;
import com.openjiuwen.marketplace.validation.AssetPackageRules;
import com.openjiuwen.marketplace.validation.PackageFileInfo;
import com.openjiuwen.marketplace.validation.PackageInspectionEngine;
import com.openjiuwen.marketplace.validation.PackageTestData;
import com.openjiuwen.marketplace.validation.PackageValidationContext;
import com.openjiuwen.marketplace.validation.PackageValidationProperties;
import com.openjiuwen.marketplace.validation.PackageValidationResult;
import com.openjiuwen.marketplace.validation.ValidatedPackage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

/** 内置扫描读取真实存储对象、核对版本与文件清单并区分阻塞失败和提示。 */
@ExtendWith(MockitoExtension.class)
class BuiltInCodeScannerTest {
    @Mock private MarketAssetFilesService assetFilesService;
    @Mock private MarketAssetVersionsService versionsService;
    @Mock private MarketAssetsService assetsService;
    @Mock private StorageService storageService;

    private final PackageInspectionEngine inspectionEngine = new PackageInspectionEngine(
            new PackageValidationProperties(), new AssetPackageRules((publisher, agents, skills) -> { }));
    private BuiltInCodeScanner scanner;

    @BeforeEach
    void setUp() {
        scanner = new BuiltInCodeScanner(assetFilesService, versionsService, assetsService,
                inspectionEngine, storageService);
    }

    @Test
    @DisplayName("读取对象存储真实包并完成版本和文件清单核对")
    void scansStoredArtifactAndFileList() throws Exception {
        Fixture fixture = fixture(PackageTestData.sample("skill-sql-reviewer"));
        stub(fixture, fixture.files(), fixture.bytes());

        var result = scanner.scan(target(fixture));

        assertThat(result.success()).isTrue();
        assertThat(result.verdict()).contains("已校验存储包完整性", "共检查 " + fixture.files().size() + " 个文件");
    }

    @Test
    @DisplayName("存储对象长度与版本记录不一致时扫描失败阻塞")
    void blocksWhenStoredArtifactDiffersFromVersion() throws Exception {
        Fixture fixture = fixture(PackageTestData.sample("skill-sql-reviewer"));
        Map<String, byte[]> entries = PackageTestData.entries("skill-sql-reviewer");
        String skillPath = "SKILL.md";
        entries.put(skillPath, (new String(entries.get(skillPath), StandardCharsets.UTF_8) + " ")
                .getBytes(StandardCharsets.UTF_8));
        byte[] tampered = PackageTestData.zip(entries);
        stub(fixture, fixture.files(), tampered);

        var result = scanner.scan(target(fixture));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("ARTIFACT_INTEGRITY");
    }

    @Test
    @DisplayName("文件清单缺少包内文件时扫描失败阻塞")
    void blocksWhenFileListMissesPackageFile() throws Exception {
        Fixture fixture = fixture(PackageTestData.sample("skill-sql-reviewer"));
        List<MarketAssetFiles> incomplete = new ArrayList<>(fixture.files());
        MarketAssetFiles removed = incomplete.remove(incomplete.size() - 1);
        stub(fixture, incomplete, fixture.bytes());

        var result = scanner.scan(target(fixture));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("版本文件清单缺少包内文件: " + removed.getPath());
    }

    @Test
    @DisplayName("包内包含元数据目录时记录提示但扫描通过")
    void warnsForMetadataDirectory() throws Exception {
        Map<String, byte[]> entries = PackageTestData.entries("skill-sql-reviewer");
        entries.put(".git/config", "metadata".getBytes(StandardCharsets.UTF_8));
        Fixture fixture = fixture(PackageTestData.zip(entries));
        stub(fixture, fixture.files(), fixture.bytes());

        var result = scanner.scan(target(fixture));

        assertThat(result.success()).isTrue();
        assertThat(result.verdict()).contains("提示", ".git 或 __MACOSX");
    }

    @Test
    @DisplayName("对象存储不存在版本包时返回明确失败")
    void failsWhenStoredObjectMissing() throws Exception {
        Fixture fixture = fixture(PackageTestData.sample("skill-sql-reviewer"));
        given(assetsService.getById("a1")).willReturn(fixture.asset());
        given(versionsService.getById("v1")).willReturn(fixture.version());
        given(assetFilesService.list(ArgumentMatchers.<Wrapper<MarketAssetFiles>>any())).willReturn(fixture.files());
        given(storageService.open(fixture.version().getFilePath(), null))
                .willThrow(new BizException(CommonErrorCode.NOT_FOUND));

        var result = scanner.scan(target(fixture));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("版本包对象不存在");
    }

    private void stub(Fixture fixture, List<MarketAssetFiles> files, byte[] storedBytes) {
        given(assetsService.getById("a1")).willReturn(fixture.asset());
        given(versionsService.getById("v1")).willReturn(fixture.version());
        given(assetFilesService.list(ArgumentMatchers.<Wrapper<MarketAssetFiles>>any())).willReturn(files);
        given(storageService.open(fixture.version().getFilePath(), null))
                .willReturn(new ByteArrayInputStream(storedBytes));
    }

    private ReviewTarget target(Fixture fixture) {
        return new ReviewTarget("a1", "v1", fixture.version().getVersion(),
                fixture.version().getFilePath(), fixture.asset().getAssetType());
    }

    private Fixture fixture(byte[] bytes) throws Exception {
        PackageValidationResult result;
        try (ValidatedPackage validated = inspectionEngine.validate(
                new ByteArrayInputStream(bytes), "package.zip", PackageValidationContext.empty())) {
            result = validated.result();
        }
        MarketAssets asset = MarketAssets.builder().assetId("a1").assetType(result.assetType().getCode())
                .name(result.name()).publisherId("publisher").build();
        MarketAssetVersions version = MarketAssetVersions.builder().versionId("v1").assetId("a1")
                .version(result.version()).filePath(StorageKeyBuilder.packageKey("a1", result.version()))
                .fileSize(result.fileSize()).artifactSha256(result.artifactSha256()).build();
        List<MarketAssetFiles> files = result.files().stream()
                .map(file -> toRow(file))
                .toList();
        return new Fixture(bytes, result, asset, version, files);
    }

    private MarketAssetFiles toRow(PackageFileInfo file) {
        return MarketAssetFiles.builder().fileId("f-" + file.path()).versionId("v1").path(file.path())
                .fileSize(Long.toString(file.fileSize())).fileSha256(file.fileSha256())
                .contentType(file.contentType()).isIcon(file.isIcon() ? 1 : 0).build();
    }

    private record Fixture(byte[] bytes, PackageValidationResult result, MarketAssets asset,
                           MarketAssetVersions version, List<MarketAssetFiles> files) { }
}
