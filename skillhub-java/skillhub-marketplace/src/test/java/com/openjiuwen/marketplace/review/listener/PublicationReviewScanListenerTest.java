package com.openjiuwen.marketplace.review.listener;

import com.openjiuwen.common.publication.AssetPublicationSubmittedEvent;
import com.openjiuwen.marketplace.review.service.ReviewWorkflowService;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 使用真实Spring事务事件分发验证提交、回滚及失败边界，不连接开发数据库或扫描服务。 */
class PublicationReviewScanListenerTest {
    private AnnotationConfigApplicationContext context;
    private ReviewWorkflowService reviews;
    private CountingTransactions transactions;

    /** 仅替代物理事务和审核服务边界，监听器及事件注册保持生产实现。 */
    @BeforeEach void setup() {
        transactions = new CountingTransactions(); reviews = mock(ReviewWorkflowService.class);
        context = new AnnotationConfigApplicationContext(); context.register(EventsConfiguration.class);
        context.registerBean(ReviewWorkflowService.class, () -> reviews);
        context.registerBean(PublicationReviewScanListener.class); context.refresh();
    }

    /** 释放当前用例的事件监听器。 */
    @AfterEach void close() { context.close(); }

    /** 事件使用上传已登记的审核ID，不构造新的送审命令。 */
    private AssetPublicationSubmittedEvent event() {
        return new AssetPublicationSubmittedEvent("a", "v", "review", "publisher", "skill-demo", "示例技能", "1.0.0");
    }

    /** 提交前禁止投递，物理提交成功后只派发原审核ID且不调用submit。 */
    @Test void dispatchesExistingReviewOnlyAfterCommit() {
        willAnswer(call -> { assertThat(transactions.commits).isEqualTo(1); return null; }).given(reviews).dispatchPendingScan("review");
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            context.publishEvent(event()); then(reviews).shouldHaveNoInteractions();
        });
        then(reviews).should().dispatchPendingScan("review"); then(reviews).shouldHaveNoMoreInteractions();
    }

    /** 数据库回滚时不启动扫描，不让后台读取未提交的资产或版本。 */
    @Test void rollbackDoesNotDispatch() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            context.publishEvent(event()); status.setRollbackOnly();
        });
        then(reviews).shouldHaveNoInteractions(); assertThat(transactions.rollbacks).isEqualTo(1);
    }

    /** 送审是事务事件，事务外发布不能绕过持久化提交边界。 */
    @Test void eventOutsideTransactionDoesNotDispatch() {
        context.publishEvent(event()); then(reviews).shouldHaveNoInteractions();
    }

    /** 提交后服务异常不改变上传受理结果，已登记扫描由保留的补偿机制恢复。 */
    @Test void dispatchFailureDoesNotTurnCommittedUploadIntoFailure() {
        willThrow(new IllegalStateException("dispatch unavailable")).given(reviews).dispatchPendingScan("review");
        assertThatCode(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> context.publishEvent(event())))
                .doesNotThrowAnyException();
        assertThat(transactions.commits).isEqualTo(1); assertThat(transactions.rollbacks).isZero();
        then(reviews).should().dispatchPendingScan("review"); then(reviews).shouldHaveNoMoreInteractions();
    }

    @Configuration(proxyBeanMethods = false) @EnableTransactionManagement static class EventsConfiguration { }

    /** 统计物理提交和回滚；实际表记录及异步扫描由数据库集成测试验证。 */
    static class CountingTransactions extends AbstractPlatformTransactionManager {
        private int commits;
        private int rollbacks;
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { commits++; }
        @Override protected void doRollback(DefaultTransactionStatus status) { rollbacks++; }
    }
}
