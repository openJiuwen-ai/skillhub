package com.openjiuwen.marketplace.files;

import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import com.openjiuwen.marketplace.service.MarketAssetFilesService;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.enums.AssetAccessAction;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.security.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 验证可信用户及指定版本准入、历史字段转换和安全投影，不访问对象存储或身份数据库。 */
class VersionFileQueryServiceTest {
    private final AssetAccessEvaluator access = mock(AssetAccessEvaluator.class);
    private final MarketAssetFilesService files = mock(MarketAssetFilesService.class);
    private final VersionFileQueryService service = new VersionFileQueryService(access, files);
    private final ArtifactPrincipal principal = new ArtifactPrincipal("reader", null, ConsumerType.USER, "reader");

    /** 仅为确切的登录主体、动作及指定版本返回可信决策，避免服务退回匿名查询。 */
    private void available(List<MarketAssetFiles> records) {
        var version = MarketAssetVersions.builder().assetId("a1").versionId("v1").build();
        given(access.decide(principal, AssetAccessAction.LIST_FILES, "a1", "v1"))
                .willReturn(new AssetAccessDecision("a1", version, version, new AssetVersionScope("a1", true, Set.of()), Set.of(AssetAccessAction.LIST_FILES)));
        given(files.findByVersion("v1")).willReturn(records);
    }

    /** 合法数据库文件行，大小沿用当前DDL的字符串类型。 */
    private MarketAssetFiles file() {
        return MarketAssetFiles.builder().versionId("v1").path("demo/SKILL.md").fileSize("1024")
                .fileSha256("a".repeat(64)).contentType("text/markdown").isIcon(0).build();
    }

    @Test void preservesValuesAndConvertsSizeAndIcon() {
        var file = file(); file.setPath("icon.png"); file.setIsIcon(1); available(List.of(file));
        var result = service.query(principal, "a1", "v1");
        assertThat(result.assetId()).isEqualTo("a1"); assertThat(result.versionId()).isEqualTo("v1");
        assertThat(result.files()).singleElement().satisfies(item -> {
            assertThat(item.fileSize()).isEqualTo(1024); assertThat(item.fileSha256()).isEqualTo("a".repeat(64)); assertThat(item.isIcon()).isTrue();
        });
        then(access).should().decide(principal, AssetAccessAction.LIST_FILES, "a1", "v1");
        then(files).should().findByVersion("v1");
    }

    @Test void emptyVersionReturnsEmptyListAndLegacyNullHashIsNotInvented() {
        available(List.of()); assertThat(service.query(principal, "a1", "v1").files()).isEmpty();
        var file = file(); file.setFileSha256(null); file.setContentType(null); available(List.of(file));
        assertThat(service.query(principal, "a1", "v1").files()).singleElement().satisfies(item -> {
            assertThat(item.fileSha256()).isNull(); assertThat(item.contentType()).isNull();
        });
    }

    @Test void rejectedVersionDoesNotReadFilesOrFallback() {
        given(access.decide(principal, AssetAccessAction.LIST_FILES, "a1", "foreign"))
                .willThrow(new BizException(CommonErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> service.query(principal, "a1", "foreign")).isInstanceOfSatisfying(BizException.class,
                failure -> assertThat(failure.getCode()).isEqualTo(10004));
        then(files).shouldHaveNoInteractions();
    }

    /** 不同登录用户的读取范围由统一服务决定；被拒绝或下架时不读取清单或回退版本。 */
    @Test void deniedUserOrOfflineVersionDoesNotReadFiles() {
        for (var error : List.of(CommonErrorCode.NOT_FOUND, CommonErrorCode.ASSET_OFFLINE)) {
            willThrow(new BizException(error)).given(access).decide(principal, AssetAccessAction.LIST_FILES, "a1", "v1");
            assertThatThrownBy(() -> service.query(principal, "a1", "v1")).isInstanceOfSatisfying(BizException.class,
                    failure -> assertThat(failure.getCode()).isEqualTo(error.getCode()));
        }
        then(files).shouldHaveNoInteractions();
    }

    /** 作者获准读取草稿时保留统一管理范围，不额外用公开上架条件覆盖权限服务的决定。 */
    @Test void trustedOwnerCanReadPermittedDraftFiles() {
        var owner = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");
        var draft = MarketAssetVersions.builder().assetId("a1").versionId("v1").moderationStatus("DRAFT").build();
        given(access.decide(owner, AssetAccessAction.LIST_FILES, "a1", "v1"))
                .willReturn(new AssetAccessDecision("a1", draft, null, new AssetVersionScope("a1", true, Set.of()),
                        Set.of(AssetAccessAction.LIST_FILES), true));
        given(files.findByVersion("v1")).willReturn(List.of(file()));
        assertThat(service.query(owner, "a1", "v1").files()).hasSize(1);
        then(access).should().decide(owner, AssetAccessAction.LIST_FILES, "a1", "v1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-1", "abc", "1.5", " 12", "9223372036854775808"})
    void malformedSizeIs422(String value) {
        var file = file(); file.setFileSize(value); available(List.of(file)); assertInvalid();
    }

    @ParameterizedTest
    @ValueSource(strings = {"../secret", "/etc/secret", "C:/secret", "demo\\secret", "demo//secret", "demo/./secret", "demo/../secret", "demo/secret\n"})
    void unsafeStoredPathsAre422(String path) {
        var file = file(); file.setPath(path); available(List.of(file)); assertInvalid();
    }

    @Test void corruptedHashOrIconAndMultipleIconsAre422() {
        var file = file(); file.setFileSha256("invalid"); available(List.of(file)); assertInvalid();
        file = file(); file.setIsIcon(2); available(List.of(file)); assertInvalid();
        file = file(); file.setIsIcon(null); available(List.of(file)); assertInvalid();
        var icon1 = file(); icon1.setIsIcon(1);
        var icon2 = file(); icon2.setPath("second.png"); icon2.setIsIcon(1);
        available(List.of(icon1, icon2)); assertInvalid();
    }

    /** 损坏存储元数据统一走已有业务错误码。 */
    private void assertInvalid() {
        assertThatThrownBy(() -> service.query(principal, "a1", "v1")).isInstanceOfSatisfying(BizException.class,
                failure -> assertThat(failure.getCode()).isEqualTo(10006));
    }
}
