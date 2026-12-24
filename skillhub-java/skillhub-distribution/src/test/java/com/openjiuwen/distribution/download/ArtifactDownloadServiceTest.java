package com.openjiuwen.distribution.download;

import com.openjiuwen.common.enums.DownloadSource;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactAccessEvaluator;
import com.openjiuwen.common.storage.StorageService;
import com.openjiuwen.common.storage.StorageWriteScope;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.distribution.service.DownloadEventsService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.*;

/** 下载流水及只读元数据约定测试。 */
@ExtendWith(MockitoExtension.class)
class ArtifactDownloadServiceTest {
    @Mock private ArtifactAccessEvaluator access;
    @Mock private StorageService storage;
    @Mock private DownloadEventsService events;
    @Mock private ArtifactRateLimiter limiter;
    @InjectMocks private ArtifactDownloadService service;

    /** 构建完整制品元数据。 */
    private MarketAssetVersions version() {
        return MarketAssetVersions.builder().versionId("v").assetId("a").version("1.0.0")
                .filePath("pkg/a/1.0.0/package.zip").fileSize(3L).artifactSha256("a".repeat(64)).build();
    }

    @Test
    @DisplayName("meta不访问对象存储、不签名、不记录下载流水")
    void metadataIsReadOnly() {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(access.decide(principal, "a", null)).willReturn(version());
        assertThat(service.meta(principal, "a", null, "127.0.0.1").versionId()).isEqualTo("v");
        then(access).should().decide(principal, "a", null);
        then(storage).shouldHaveNoInteractions();
        then(events).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("下载事件保存访问主体和版本，真实下载耗时保持空值")
    void downloadAppendsEvent() {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(access.decide(principal, "a", "v")).willReturn(version());
        given(events.save(any())).willReturn(true);
        service.prepare(principal, "a", "v", DownloadSource.CLI, "127.0.0.1");
        then(storage).should().metadata("pkg/a/1.0.0/package.zip");
        then(events).should().save(argThat(e -> e.getVersionId().equals("v") && e.getConsumerType().equals("user")
                && e.getConsumerId().equals("user")
                && e.getSource().equals("cli") && e.getDurationMs() == null));
    }

    @Test @DisplayName("新隔离路径按数据库实际位置读取，仍保留旧路径支持")
    void downloadUsesPersistedIsolatedKey() {
        var version = version(); String key = StorageWriteScope.allocate().packageFile("a", "1.0.0").key(); version.setFilePath(key);
        given(access.decide(any(), eq("a"), eq("v"))).willReturn(version); given(events.save(any())).willReturn(true);
        assertThat(service.prepare(ArtifactPrincipal.anonymous(), "a", "v", DownloadSource.WEB, "127.0.0.1").getFilePath()).isEqualTo(key);
        then(storage).should().metadata(key); then(storage).shouldHaveNoMoreInteractions();
    }

    @Test @DisplayName("隔离目录不能放宽资产归属或允许任意数据库路径")
    void malformedAndCrossAssetKeysNeverReachStorage() {
        var version = version(); given(access.decide(any(), eq("a"), eq("v"))).willReturn(version);
        for (String key : new String[]{StorageWriteScope.allocate().packageFile("other", "1.0.0").key(),
                StorageWriteScope.allocate().packageFile("a", "2.0.0").key(), "pkg/a/1.0.0/arbitrary/package.zip"}) {
            version.setFilePath(key);
            assertThatThrownBy(() -> service.prepare(ArtifactPrincipal.anonymous(), "a", "v", DownloadSource.WEB, "127.0.0.1")).isInstanceOf(BizException.class);
        }
        then(storage).shouldHaveNoInteractions(); then(events).shouldHaveNoInteractions();
    }

    /** 登录用户仍不能绕过资产/版本授权；拒绝后无存储读取及下载流水副作用。 */
    @Test @DisplayName("登录后仍拒绝未授权的私有资产或指定版本")
    void deniedResourceDoesNotReachStorageOrEvents() {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(access.decide(principal, "a", "v")).willThrow(new BizException(CommonErrorCode.NOT_FOUND));
        assertThatThrownBy(() -> service.meta(principal, "a", "v", "127.0.0.1"))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10004));
        assertThatThrownBy(() -> service.prepare(principal, "a", "v", DownloadSource.WEB, "127.0.0.1"))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10004));
        then(storage).shouldHaveNoInteractions(); then(events).shouldHaveNoInteractions();
    }

    /** 对象不存在或不可用时不记录成功的下载请求，不放行签名阶段。 */
    @Test @DisplayName("登录下载检查对象失败后不写下载流水")
    void missingObjectDoesNotWriteDownloadEvent() {
        var principal = new ArtifactPrincipal("user", null, ConsumerType.USER, "user");
        given(access.decide(principal, "a", "v")).willReturn(version());
        given(storage.metadata("pkg/a/1.0.0/package.zip")).willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE));
        assertThatThrownBy(() -> service.prepare(principal, "a", "v", DownloadSource.WEB, "127.0.0.1"))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10009));
        then(events).shouldHaveNoInteractions();
    }
}
