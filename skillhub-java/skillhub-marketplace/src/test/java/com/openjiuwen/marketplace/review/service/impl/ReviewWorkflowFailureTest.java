package com.openjiuwen.marketplace.review.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.enums.ScanStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.redis.DistributedLock;
import com.openjiuwen.marketplace.entity.MarketAssetScans;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.review.engine.BuiltInCodeScanner;
import com.openjiuwen.marketplace.review.engine.ScanNodeDispatcher;
import com.openjiuwen.marketplace.review.support.ReviewHistorySnapshotWriter;
import com.openjiuwen.marketplace.review.support.ReviewOperationLockGuard;
import com.openjiuwen.marketplace.service.MarketAssetScansService;
import com.openjiuwen.marketplace.service.MarketReviewFlowsService;
import com.openjiuwen.marketplace.service.MarketReviewRecordsService;
import com.openjiuwen.marketplace.service.MarketScanEndpointsService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

/** 内置扫描失败方案 B：禁止通过/重试，保留扫描中状态并允许人工驳回留痕。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReviewWorkflowFailureTest {
    private static final String REVIEW_ID = "r1";
    private static final String ASSET_ID = "a1";
    private static final String VERSION_ID = "v1";
    private static final String PUBLISHER_ID = "publisher";
    private static final String REVIEWER_ID = "reviewer";

    @Mock private MarketAssetsService assetsService;
    @Mock private MarketAssetVersionsService versionsService;
    @Mock private MarketReviewRecordsService reviewRecordsService;
    @Mock private MarketReviewFlowsService reviewFlowsService;
    @Mock private MarketScanEndpointsService scanEndpointsService;
    @Mock private MarketAssetScansService assetScansService;
    @Mock private ScanNodeDispatcher scanNodeDispatcher;
    @Mock private BuiltInCodeScanner builtInCodeScanner;
    @Mock private ReviewHistorySnapshotWriter historySnapshotWriter;
    @Mock private ThreadPoolTaskExecutor reviewScanExecutor;
    @Mock private DistributedLock distributedLock;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private ApplicationEventPublisher events;

    private ReviewWorkflowServiceImpl workflow;
    private MarketReviewRecords review;
    private MarketAssetVersions version;
    private MarketAssets asset;

    @BeforeEach
    void setUp() {
        // Lambda 更新参数会解析实体列映射，单元测试不启动 Spring，需显式初始化共享映射缓存。
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "review-workflow-test");
        TableInfoHelper.initTableInfo(assistant, MarketReviewRecords.class);
        TableInfoHelper.initTableInfo(assistant, MarketAssetVersions.class);
        workflow = new ReviewWorkflowServiceImpl(assetsService, versionsService, reviewRecordsService,
                reviewFlowsService, scanEndpointsService, assetScansService, scanNodeDispatcher,
                builtInCodeScanner, historySnapshotWriter, reviewScanExecutor, distributedLock,
                new ReviewOperationLockGuard(distributedLock, 60000), 60000, transactionManager, events);
        given(distributedLock.tryLockAutoRenewal(anyString(), anyLong())).willReturn("owner");
        asset = MarketAssets.builder().assetId(ASSET_ID).assetType(AssetType.SKILL.getCode())
                .name("skill-demo").publisherId(PUBLISHER_ID).build();
        version = MarketAssetVersions.builder().versionId(VERSION_ID).assetId(ASSET_ID)
                .version("1.0.0").moderationStatus(ModerationStatus.PENDING.getCode()).build();
        review = MarketReviewRecords.builder().reviewRecordId(REVIEW_ID).assetId(ASSET_ID)
                .versionId(VERSION_ID).status(ReviewStatus.SCANNING.getCode()).createdBy(PUBLISHER_ID).build();
        given(assetsService.getById(ASSET_ID)).willReturn(asset);
        given(versionsService.getById(VERSION_ID)).willReturn(version);
        given(reviewRecordsService.getById(REVIEW_ID)).willReturn(review);
    }

    @Test
    @DisplayName("内置扫描失败不可重试")
    void retryingBuiltInFailureIsRejected() {
        given(assetScansService.list(ArgumentMatchers.<Wrapper<MarketAssetScans>>any()))
                .willReturn(List.of(scan(null, ScanStatus.FAILED)));

        assertThatThrownBy(() -> workflow.retryFailedNode(REVIEW_ID, "built-in-scan"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(CommonErrorCode.CONFLICT.getCode());
                    assertThat(ex.getMessage()).contains("内置代码扫描失败不可重试");
                });
        then(reviewScanExecutor).should(never()).execute(any(Runnable.class));
    }

    @Test
    @DisplayName("内置扫描失败不可人工通过")
    void approvingBuiltInFailureIsRejected() {
        given(assetScansService.list(ArgumentMatchers.<Wrapper<MarketAssetScans>>any()))
                .willReturn(List.of(scan(null, ScanStatus.FAILED)));

        assertThatThrownBy(() -> workflow.approve(REVIEW_ID, REVIEWER_ID))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(CommonErrorCode.CONFLICT.getCode());
                    assertThat(ex.getMessage()).contains("内置代码扫描未通过");
                });
        then(reviewRecordsService).should(never()).update(any());
        then(historySnapshotWriter).should(never()).write(any());
    }

    @Test
    @DisplayName("内置扫描失败时审核员可从扫描中手工驳回并保留审核人、原因和快照")
    void rejectingScanningReviewWithBuiltInFailureRecordsTrace() {
        given(assetScansService.list(ArgumentMatchers.<Wrapper<MarketAssetScans>>any()))
                .willReturn(List.of(scan(null, ScanStatus.FAILED), scan("endpoint-1", ScanStatus.PENDING)));

        workflow.reject(REVIEW_ID, REVIEWER_ID, "内置代码扫描发现敏感凭据");

        assertThat(review.getStatus()).isEqualTo(ReviewStatus.REJECTED.getCode());
        assertThat(review.getReviewerId()).isEqualTo(REVIEWER_ID);
        assertThat(review.getRejectReason()).isEqualTo("内置代码扫描发现敏感凭据");
        assertThat(review.getReviewedAt()).isNotNull();
        assertThat(review.getUpdateBy()).isEqualTo(REVIEWER_ID);
        assertThat(version.getModerationStatus()).isEqualTo(ModerationStatus.REJECTED.getCode());
        assertThat(version.getUpdateBy()).isEqualTo(REVIEWER_ID);
        then(reviewRecordsService).should().update(any());
        then(versionsService).should().update(any());
        then(historySnapshotWriter).should().write(review);
        then(reviewScanExecutor).should(never()).execute(any(Runnable.class));
    }

    @Test
    @DisplayName("内置扫描通过但仍在扫描中的审核不能提前驳回")
    void rejectingNormalScanningReviewIsRejected() {
        given(assetScansService.list(ArgumentMatchers.<Wrapper<MarketAssetScans>>any()))
                .willReturn(List.of(scan(null, ScanStatus.DONE)));

        assertThatThrownBy(() -> workflow.reject(REVIEW_ID, REVIEWER_ID, "提前驳回"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(CommonErrorCode.CONFLICT.getCode());
                    assertThat(ex.getMessage()).contains("审核状态不允许从 scanning 变更为 rejected");
                });
        assertThat(review.getStatus()).isEqualTo(ReviewStatus.SCANNING.getCode());
        then(historySnapshotWriter).should(never()).write(any());
    }

    @Test
    @DisplayName("不限制发布者审核本人资产，发布者可正常驳回")
    void publisherCanReviewOwnAsset() {
        given(assetScansService.list(ArgumentMatchers.<Wrapper<MarketAssetScans>>any()))
                .willReturn(List.of(scan(null, ScanStatus.FAILED)));

        workflow.reject(REVIEW_ID, PUBLISHER_ID, "发布者自行驳回");

        assertThat(review.getStatus()).isEqualTo(ReviewStatus.REJECTED.getCode());
        assertThat(review.getReviewerId()).isEqualTo(PUBLISHER_ID);
        assertThat(review.getRejectReason()).isEqualTo("发布者自行驳回");
        then(historySnapshotWriter).should().write(review);
    }

    @Test
    @DisplayName("普通待审核记录驳回流程保持可用")
    void rejectingPendingReviewStillWorks() {
        review.setStatus(ReviewStatus.PENDING.getCode());
        given(assetScansService.list(ArgumentMatchers.<Wrapper<MarketAssetScans>>any())).willReturn(List.of());

        workflow.reject(REVIEW_ID, REVIEWER_ID, "人工审核驳回");

        assertThat(review.getStatus()).isEqualTo(ReviewStatus.REJECTED.getCode());
        assertThat(review.getReviewerId()).isEqualTo(REVIEWER_ID);
        assertThat(review.getRejectReason()).isEqualTo("人工审核驳回");
        then(historySnapshotWriter).should().write(review);
    }

    @Test
    @DisplayName("外部扫描失败仍可重试")
    void retryingExternalFailureStillWorks() {
        given(assetScansService.list(ArgumentMatchers.<Wrapper<MarketAssetScans>>any()))
                .willReturn(List.of(scan("endpoint-1", ScanStatus.FAILED)));

        workflow.retryFailedNode(REVIEW_ID, "external-scan");

        then(reviewScanExecutor).should().execute(any(Runnable.class));
    }

    private MarketAssetScans scan(String endpointId, ScanStatus status) {
        return MarketAssetScans.builder().scanId(endpointId == null ? "built-in-scan" : "external-scan")
                .assetId(ASSET_ID).versionId(VERSION_ID).runId(REVIEW_ID)
                .endpointId(endpointId).status(status.getCode()).build();
    }
}
