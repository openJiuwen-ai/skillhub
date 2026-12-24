package com.openjiuwen.marketplace.review.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.enums.AuditObjectType;
import com.openjiuwen.common.enums.AuditOperationType;
import com.openjiuwen.common.enums.AuditSource;
import com.openjiuwen.common.enums.AuditStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.common.redis.DistributedLock;
import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import com.openjiuwen.marketplace.review.engine.ScanEndpointUrlValidator;
import com.openjiuwen.marketplace.review.model.internal.OperatorInfo;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowDeleteRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowSaveRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowToggleRequest;
import com.openjiuwen.marketplace.review.model.request.ScanEndpointDeleteRequest;
import com.openjiuwen.marketplace.review.model.request.ScanEndpointSaveRequest;
import com.openjiuwen.marketplace.review.support.ReviewOperationLockGuard;
import com.openjiuwen.marketplace.review.support.ScanHeaderProcessor;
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

import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

/** 审核流程与扫描服务配置的操作人字段、权限相关前置校验和配置审计。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReviewConfigAuditTest {
    @Mock private MarketReviewFlowsService reviewFlowsService;
    @Mock private MarketScanEndpointsService scanEndpointsService;
    @Mock private MarketReviewRecordsService reviewRecordsService;
    @Mock private DistributedLock distributedLock;
    @Mock private AuditLogWriter auditLogWriter;

    private ReviewFlowConfigServiceImpl reviewFlowService;
    private ScanEndpointConfigServiceImpl scanEndpointService;

    @BeforeEach
    void setUp() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "review-config-audit-test");
        TableInfoHelper.initTableInfo(assistant, MarketReviewRecords.class);
        TableInfoHelper.initTableInfo(assistant, MarketScanEndpoints.class);
        TableInfoHelper.initTableInfo(assistant, com.openjiuwen.marketplace.entity.MarketReviewFlows.class);
        given(distributedLock.tryLockAutoRenewal(anyString(), anyLong())).willReturn("owner");
        var guard = new ReviewOperationLockGuard(distributedLock, 60000);
        reviewFlowService = new ReviewFlowConfigServiceImpl(reviewFlowsService, scanEndpointsService,
                reviewRecordsService, guard, auditLogWriter);
        scanEndpointService = new ScanEndpointConfigServiceImpl(scanEndpointsService, reviewFlowsService,
                reviewRecordsService, new ScanHeaderProcessor(new ObjectMapper()),
                new ScanEndpointUrlValidator(false, false, ""), guard, auditLogWriter);
    }

    @Test
    @DisplayName("新增审核流程写入创建人、更新人和配置审计")
    void saveFlowRecordsOperatorAndAudit() {
        given(scanEndpointsService.getById("e1")).willReturn(MarketScanEndpoints.builder()
                .endpointId("e1").name("扫描服务").enabled(1).build());
        given(reviewFlowsService.saveBatch(ArgumentMatchers.<Collection<com.openjiuwen.marketplace.entity.MarketReviewFlows>>any()))
                .willReturn(true);
        OperatorInfo operator = new OperatorInfo("reviewer-1", "审核员");

        reviewFlowService.saveFlow(new ReviewFlowSaveRequest(null, "流程A",
                List.of(new com.openjiuwen.marketplace.review.model.request.ReviewFlowNodeRequest(
                        "e1", 1, true, true))), operator);

        ArgumentCaptor<Collection<com.openjiuwen.marketplace.entity.MarketReviewFlows>> rows =
                ArgumentCaptor.forClass(Collection.class);
        then(reviewFlowsService).should().saveBatch(rows.capture());
        var row = rows.getValue().iterator().next();
        assertThat(row.getCreatedBy()).isEqualTo("reviewer-1");
        assertThat(row.getUpdateBy()).isEqualTo("reviewer-1");
        assertThat(row.getUpdateTime()).isNotNull();
        AuditEvent event = auditEvent();
        assertThat(event.getObjectType()).isEqualTo(AuditObjectType.CONFIG.getCode());
        assertThat(event.getObjectId()).isEqualTo(row.getFlowId());
        assertThat(event.getObjectName()).isEqualTo("流程A");
        assertThat(event.getOperationType()).isEqualTo(AuditOperationType.REVIEW_FLOW_SAVE.getCode());
        assertThat(event.getOperatorId()).isEqualTo("reviewer-1");
        assertThat(event.getOperatorName()).isEqualTo("审核员");
        assertThat(event.getStatus()).isEqualTo(AuditStatus.SUCCESS.getCode());
        assertThat(event.getSource()).isEqualTo(AuditSource.API.getCode());
    }

    @Test
    @DisplayName("审核流程启停更新更新人并写配置审计")
    void toggleFlowRecordsOperatorAndAudit() {
        given(reviewFlowsService.list(ArgumentMatchers.<Wrapper<com.openjiuwen.marketplace.entity.MarketReviewFlows>>any()))
                .willReturn(List.of(com.openjiuwen.marketplace.entity.MarketReviewFlows.builder()
                        .flowId("f1").flowName("流程A").build()));
        given(reviewRecordsService.count(ArgumentMatchers.<Wrapper<MarketReviewRecords>>any())).willReturn(0L);
        given(reviewFlowsService.update(ArgumentMatchers.<Wrapper<com.openjiuwen.marketplace.entity.MarketReviewFlows>>any()))
                .willReturn(true);

        reviewFlowService.toggleFlow(new ReviewFlowToggleRequest("f1", false),
                new OperatorInfo("reviewer-2", "审核员二"));

        ArgumentCaptor<LambdaUpdateWrapper<com.openjiuwen.marketplace.entity.MarketReviewFlows>> wrapper =
                ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        then(reviewFlowsService).should().update(wrapper.capture());
        assertThat(wrapper.getValue().getSqlSet()).contains("update_by");
        AuditEvent event = auditEvent();
        assertThat(event.getOperationType()).isEqualTo(AuditOperationType.REVIEW_FLOW_TOGGLE.getCode());
        assertThat(event.getObjectId()).isEqualTo("f1");
        assertThat(event.getOperatorId()).isEqualTo("reviewer-2");
    }

    @Test
    @DisplayName("删除审核流程按流程写配置审计")
    void deleteFlowWritesAudit() {
        given(reviewFlowsService.list(ArgumentMatchers.<Wrapper<com.openjiuwen.marketplace.entity.MarketReviewFlows>>any()))
                .willReturn(List.of(com.openjiuwen.marketplace.entity.MarketReviewFlows.builder()
                        .flowId("f1").flowName("流程A").build()));
        given(reviewRecordsService.list(ArgumentMatchers.<Wrapper<MarketReviewRecords>>any()))
                .willReturn(List.of());
        given(reviewFlowsService.remove(any())).willReturn(true);

        reviewFlowService.deleteFlow(new ReviewFlowDeleteRequest(List.of("f1")),
                new OperatorInfo("reviewer-1", "审核员"));

        AuditEvent event = auditEvent();
        assertThat(event.getObjectType()).isEqualTo(AuditObjectType.CONFIG.getCode());
        assertThat(event.getObjectId()).isEqualTo("f1");
        assertThat(event.getObjectName()).isEqualTo("流程A");
        assertThat(event.getOperationType()).isEqualTo(AuditOperationType.REVIEW_FLOW_DELETE.getCode());
    }

    @Test
    @DisplayName("新增扫描服务写入创建人、更新人和配置审计")
    void saveEndpointRecordsOperatorAndAudit() {
        given(scanEndpointsService.save(any())).willReturn(true);

        scanEndpointService.saveEndpoint(new ScanEndpointSaveRequest(null, "扫描服务", "GET",
                        "https://scan.example.com/run", null, null, 30, 1, true),
                new OperatorInfo("admin-1", "系统管理员"));

        ArgumentCaptor<MarketScanEndpoints> saved = ArgumentCaptor.forClass(MarketScanEndpoints.class);
        then(scanEndpointsService).should().save(saved.capture());
        MarketScanEndpoints endpoint = saved.getValue();
        assertThat(endpoint.getCreatedBy()).isEqualTo("admin-1");
        assertThat(endpoint.getUpdateBy()).isEqualTo("admin-1");
        AuditEvent event = auditEvent();
        assertThat(event.getObjectType()).isEqualTo(AuditObjectType.SCAN.getCode());
        assertThat(event.getObjectId()).isEqualTo(endpoint.getEndpointId());
        assertThat(event.getObjectName()).isEqualTo("扫描服务");
        assertThat(event.getOperationType()).isEqualTo(AuditOperationType.SCAN_ENDPOINT_SAVE.getCode());
        assertThat(event.getOperatorId()).isEqualTo("admin-1");
        assertThat(event.getOperatorName()).isEqualTo("系统管理员");
    }

    @Test
    @DisplayName("删除扫描服务按服务写配置审计")
    void deleteEndpointWritesAudit() {
        MarketScanEndpoints endpoint = MarketScanEndpoints.builder().endpointId("e1").name("扫描服务").build();
        given(scanEndpointsService.listByIds(List.of("e1"))).willReturn(List.of(endpoint));
        given(reviewFlowsService.list(ArgumentMatchers.<Wrapper<com.openjiuwen.marketplace.entity.MarketReviewFlows>>any()))
                .willReturn(List.of());

        scanEndpointService.deleteEndpoint(new ScanEndpointDeleteRequest(List.of("e1")),
                new OperatorInfo("admin-1", "系统管理员"));

        then(scanEndpointsService).should().removeByIds(List.of("e1"));
        AuditEvent event = auditEvent();
        assertThat(event.getObjectType()).isEqualTo(AuditObjectType.SCAN.getCode());
        assertThat(event.getObjectId()).isEqualTo("e1");
        assertThat(event.getObjectName()).isEqualTo("扫描服务");
        assertThat(event.getOperationType()).isEqualTo(AuditOperationType.SCAN_ENDPOINT_DELETE.getCode());
    }

    @Test
    @DisplayName("配置写操作拒绝空操作人")
    void configWriteRejectsMissingOperator() {
        assertThatThrownBy(() -> reviewFlowService.deleteFlow(new ReviewFlowDeleteRequest(List.of("f1")), null))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(CommonErrorCode.UNAUTHORIZED.getCode()));
        assertThatThrownBy(() -> scanEndpointService.deleteEndpoint(
                new ScanEndpointDeleteRequest(List.of("e1")), null))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(CommonErrorCode.UNAUTHORIZED.getCode()));
    }

    private AuditEvent auditEvent() {
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        then(auditLogWriter).should().write(captor.capture());
        return captor.getValue();
    }
}
