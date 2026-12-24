package com.openjiuwen.marketplace.publication;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.openjiuwen.marketplace.entity.*;
import com.openjiuwen.marketplace.service.*;
import com.openjiuwen.common.error.BizException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import java.time.LocalDateTime;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 送审登记必须包含内置待扫描任务，不能把静态校验当作扫描执行成功。 */
class ReviewSubmissionServiceTest {
    private final MarketReviewFlowsService flows = mock(MarketReviewFlowsService.class);
    private final MarketScanEndpointsService endpoints = mock(MarketScanEndpointsService.class);
    private final MarketReviewRecordsService reviews = mock(MarketReviewRecordsService.class);
    private final MarketAssetScansService scans = mock(MarketAssetScansService.class);
    private final ReviewSubmissionService service = new ReviewSubmissionService(flows, endpoints, reviews, scans);

    @Test void absentFlowStillCreatesScanningReviewAndPendingBuiltinTask() {
        given(reviews.save(any())).willReturn(true); given(scans.save(any())).willReturn(true);
        service.enqueue("r1", "a1", "v1", "publisher", service.prepare(null), LocalDateTime.now());
        then(reviews).should().save(argThat(row -> "scanning".equals(row.getStatus()) && row.getFlowId() == null));
        then(scans).should().save(argThat(row -> row.getEndpointId() == null && "pending".equals(row.getStatus())
                && "r1".equals(row.getRunId()) && row.getStartedAt() == null && row.getFinishedAt() == null));
        then(flows).shouldHaveNoInteractions(); then(endpoints).shouldHaveNoInteractions();
    }

    @Test void validatesExternalFlowAndKeepsItsTasksBehindBuiltin() {
        var step = MarketReviewFlows.builder().flowId("f1").flowName("流程").flowStepId("s1").endpointId("e1").sortNo(1).enabled(1).blockOnFail(0).build();
        given(flows.list(ArgumentMatchers.<Wrapper<MarketReviewFlows>>any())).willReturn(List.of(step));
        given(endpoints.getById("e1")).willReturn(MarketScanEndpoints.builder().enabled(1).url("https://scan.example.org/run").build());
        given(reviews.save(any())).willReturn(true); given(scans.save(any())).willReturn(true);
        service.enqueue("r1", "a1", "v1", "publisher", service.prepare("f1"), LocalDateTime.now());
        then(scans).should(times(2)).save(any()); then(scans).should().save(argThat(row -> row.getEndpointId() == null));
        step.setEnabled(0); assertThatThrownBy(() -> service.prepare("f1")).isInstanceOf(BizException.class);
    }

    @Test void missingFlowOrDisabledEndpointIsRejected() {
        given(flows.list(ArgumentMatchers.<Wrapper<MarketReviewFlows>>any())).willReturn(List.of());
        assertThatThrownBy(() -> service.prepare("missing")).isInstanceOf(BizException.class);
        given(flows.list(ArgumentMatchers.<Wrapper<MarketReviewFlows>>any())).willReturn(List.of(
                MarketReviewFlows.builder().flowId("f1").flowStepId("s1").endpointId("e1").sortNo(1).enabled(1).blockOnFail(1).build()));
        given(endpoints.getById("e1")).willReturn(MarketScanEndpoints.builder().enabled(0).url("https://scan.example.org/run").build());
        assertThatThrownBy(() -> service.prepare("f1")).isInstanceOf(BizException.class);
    }
}
