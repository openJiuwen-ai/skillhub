package com.openjiuwen.marketplace.review.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.service.MarketAssetsService;
import com.openjiuwen.common.data.service.MarketAssetVersionsService;
import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.PublishResult;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.publication.ReviewDecisionEvent;
import com.openjiuwen.common.redis.DistributedLock;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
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
import org.mockito.ArgumentCaptor;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

/** 审核通过/驳回后的版本发布结果、资产生命周期和索引事件闭环。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReviewDecisionPublishTest {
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
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "review-decision-publish-test");
        TableInfoHelper.initTableInfo(assistant, MarketReviewRecords.class);
        TableInfoHelper.initTableInfo(assistant, MarketAssetVersions.class);
        TableInfoHelper.initTableInfo(assistant, MarketAssets.class);
        workflow = new ReviewWorkflowServiceImpl(assetsService, versionsService, reviewRecordsService,
                reviewFlowsService, scanEndpointsService, assetScansService, scanNodeDispatcher,
                builtInCodeScanner, historySnapshotWriter, reviewScanExecutor, distributedLock,
                new ReviewOperationLockGuard(distributedLock, 60000), 60000, transactionManager, events);
        given(distributedLock.tryLockAutoRenewal(anyString(), anyLong())).willReturn("owner");
        given(reviewRecordsService.update(any())).willReturn(true);
        given(versionsService.update(any())).willReturn(true);
        given(assetsService.update(any())).willReturn(true);
        given(assetScansService.list(ArgumentMatchers.<Wrapper<MarketAssetScans>>any())).willReturn(List.of());
        review = MarketReviewRecords.builder().reviewRecordId(REVIEW_ID).assetId(ASSET_ID)
                .versionId(VERSION_ID).status(ReviewStatus.PENDING.getCode()).createdBy(PUBLISHER_ID).build();
        version = MarketAssetVersions.builder().versionId(VERSION_ID).assetId(ASSET_ID)
                .version("1.0.0").moderationStatus(ModerationStatus.PENDING.getCode())
                .publishResult(PublishResult.PENDING.getCode()).build();
        asset = MarketAssets.builder().assetId(ASSET_ID).assetType(AssetType.SKILL.getCode())
                .publisherId(PUBLISHER_ID).lifecycle(Lifecycle.DRAFT.getCode()).build();
        given(reviewRecordsService.getById(REVIEW_ID)).willReturn(review);
        given(versionsService.getById(VERSION_ID)).willReturn(version);
        given(assetsService.getById(ASSET_ID)).willReturn(asset);
    }

    @Test
    @DisplayName("首次发布审核通过后版本发布成功、资产上架并刷新索引")
    void approvingDraftAssetPublishesVersionAndAsset() {
        workflow.approve(REVIEW_ID, REVIEWER_ID);

        assertThat(review.getStatus()).isEqualTo(ReviewStatus.APPROVED.getCode());
        assertThat(review.getReviewerId()).isEqualTo(REVIEWER_ID);
        assertThat(version.getModerationStatus()).isEqualTo(ModerationStatus.APPROVED.getCode());
        assertThat(version.getPublishResult()).isEqualTo(PublishResult.SUCCESS.getCode());
        assertThat(version.getUpdateBy()).isEqualTo(REVIEWER_ID);
        assertThat(asset.getLifecycle()).isEqualTo(Lifecycle.PUBLISHED.getCode());
        assertThat(asset.getUpdateBy()).isEqualTo(REVIEWER_ID);
        then(assetsService).should().update(any());
        then(historySnapshotWriter).should().write(review);
        assertThat(publishedIndexEvent().assetIds()).containsExactly(ASSET_ID);
        ReviewDecisionEvent decision = publishedDecisionEvent();
        assertThat(decision.decision()).isEqualTo(ReviewStatus.APPROVED);
        assertThat(decision.reviewerId()).isEqualTo(REVIEWER_ID);
        assertThat(decision.publisherId()).isEqualTo(PUBLISHER_ID);
        assertThat(decision.rejectReason()).isNull();
    }

    @Test
    @DisplayName("已发布资产追加版本通过时保持资产生命周期并刷新索引")
    void approvingNewVersionKeepsPublishedAsset() {
        asset.setLifecycle(Lifecycle.PUBLISHED.getCode());

        workflow.approve(REVIEW_ID, REVIEWER_ID);

        assertThat(version.getPublishResult()).isEqualTo(PublishResult.SUCCESS.getCode());
        assertThat(asset.getLifecycle()).isEqualTo(Lifecycle.PUBLISHED.getCode());
        then(assetsService).should(never()).update(any());
        assertThat(publishedIndexEvent().assetIds()).containsExactly(ASSET_ID);
        assertThat(publishedDecisionEvent().decision()).isEqualTo(ReviewStatus.APPROVED);
    }

    @Test
    @DisplayName("审核驳回后版本发布失败且不改变资产状态和索引")
    void rejectingReviewMarksPublishFailedWithoutAssetChange() {
        asset.setLifecycle(Lifecycle.PUBLISHED.getCode());

        workflow.reject(REVIEW_ID, REVIEWER_ID, "审核不通过");

        assertThat(review.getStatus()).isEqualTo(ReviewStatus.REJECTED.getCode());
        assertThat(version.getModerationStatus()).isEqualTo(ModerationStatus.REJECTED.getCode());
        assertThat(version.getPublishResult()).isEqualTo(PublishResult.FAILED.getCode());
        assertThat(version.getUpdateBy()).isEqualTo(REVIEWER_ID);
        assertThat(asset.getLifecycle()).isEqualTo(Lifecycle.PUBLISHED.getCode());
        then(assetsService).should(never()).update(any());
        then(historySnapshotWriter).should().write(review);
        var published = publishedEvents();
        assertThat(published).noneMatch(AssetIndexChangedEvent.class::isInstance);
        ReviewDecisionEvent decision = publishedDecisionEvent();
        assertThat(decision.decision()).isEqualTo(ReviewStatus.REJECTED);
        assertThat(decision.rejectReason()).isEqualTo("审核不通过");
    }

    private List<Object> publishedEvents() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        then(events).should(org.mockito.Mockito.atLeastOnce()).publishEvent(captor.capture());
        return captor.getAllValues();
    }

    private AssetIndexChangedEvent publishedIndexEvent() {
        return publishedEvents().stream()
                .filter(AssetIndexChangedEvent.class::isInstance)
                .map(AssetIndexChangedEvent.class::cast)
                .findFirst().orElseThrow();
    }

    private ReviewDecisionEvent publishedDecisionEvent() {
        return publishedEvents().stream()
                .filter(ReviewDecisionEvent.class::isInstance)
                .map(ReviewDecisionEvent.class::cast)
                .findFirst().orElseThrow();
    }
}
