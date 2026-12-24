package com.openjiuwen.governance.publication;

import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.publication.ReviewDecisionEvent;
import com.openjiuwen.governance.service.AuditLogsService;
import com.openjiuwen.governance.service.SiteNotificationsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

/** 使用真实 Spring 事务事件验证审核决策审计和通知的提交、回滚及失败传播。 */
class ReviewGovernanceListenerTest {
    private AnnotationConfigApplicationContext context;
    private AuditLogsService audits;
    private SiteNotificationsService notifications;
    private CountingTransactionManager transactions;

    @BeforeEach
    void setup() {
        context = new AnnotationConfigApplicationContext();
        audits = org.mockito.Mockito.mock(AuditLogsService.class);
        notifications = org.mockito.Mockito.mock(SiteNotificationsService.class);
        var users = org.mockito.Mockito.mock(UsersService.class);
        given(users.getById("reviewer")).willReturn(Users.builder().name("审核员").build());
        transactions = new CountingTransactionManager();
        context.register(EventsConfiguration.class);
        context.registerBean("transactionManager", PlatformTransactionManager.class, () -> transactions);
        context.registerBean(AuditLogsService.class, () -> audits);
        context.registerBean(SiteNotificationsService.class, () -> notifications);
        context.registerBean(UsersService.class, () -> users);
        context.registerBean(ReviewGovernanceListener.class);
        context.refresh();
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    @DisplayName("审核通过写入 review_approve 审计和发布者通知")
    void writesApprovalAuditAndNotification() {
        given(audits.save(any())).willReturn(true);
        given(notifications.save(any())).willReturn(true);

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            context.publishEvent(event(ReviewStatus.APPROVED, null));
            then(audits).shouldHaveNoInteractions();
            then(notifications).shouldHaveNoInteractions();
        });

        then(audits).should().save(org.mockito.ArgumentMatchers.argThat(audit ->
                "review".equals(audit.getObjectType())
                        && "r1".equals(audit.getObjectId())
                        && "测试技能".equals(audit.getObjectName())
                        && "skill-demo".equals(audit.getObjectPackage())
                        && "1.0.0".equals(audit.getObjectVersion())
                        && "review_approve".equals(audit.getOperationType())
                        && "success".equals(audit.getStatus())
                        && "reviewer".equals(audit.getOperatorId())
                        && "审核员".equals(audit.getOperatorName())
                        && "api".equals(audit.getSource())));
        then(notifications).should().save(org.mockito.ArgumentMatchers.argThat(notification ->
                "publisher".equals(notification.getUserId())
                        && "review".equals(notification.getType())
                        && "资产审核通过".equals(notification.getTitle())
                        && notification.getContent().contains("skill-demo 1.0.0 已通过审核")
                        && notification.getIsRead() == 0));
        assertThat(transactions.commits).isEqualTo(1);
        assertThat(transactions.rollbacks).isZero();
    }

    @Test
    @DisplayName("审核驳回写入 review_reject 审计并通知包含驳回原因")
    void writesRejectionAuditAndNotificationWithReason() {
        given(audits.save(any())).willReturn(true);
        given(notifications.save(any())).willReturn(true);

        new TransactionTemplate(transactions).executeWithoutResult(status ->
                context.publishEvent(event(ReviewStatus.REJECTED, "包含敏感凭据")));

        then(audits).should().save(org.mockito.ArgumentMatchers.argThat(audit ->
                "review_reject".equals(audit.getOperationType())
                        && "review".equals(audit.getObjectType())));
        then(notifications).should().save(org.mockito.ArgumentMatchers.argThat(notification ->
                "资产审核驳回".equals(notification.getTitle())
                        && notification.getContent().contains("包含敏感凭据")));
    }

    @Test
    @DisplayName("审核事务回滚时不写审计和通知")
    void rolledBackDecisionDoesNotWriteGovernanceRecords() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            context.publishEvent(event(ReviewStatus.APPROVED, null));
            status.setRollbackOnly();
        });

        then(audits).shouldHaveNoInteractions();
        then(notifications).shouldHaveNoInteractions();
        assertThat(transactions.commits).isZero();
        assertThat(transactions.rollbacks).isEqualTo(1);
    }

    @Test
    @DisplayName("治理审计写入失败时回滚审核决策事务")
    void governanceFailureRejectsOriginalTransaction() {
        given(audits.save(any())).willReturn(false);
        given(notifications.save(any())).willReturn(true);

        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status ->
                context.publishEvent(event(ReviewStatus.APPROVED, null))))
                .isInstanceOf(BizException.class);
        assertThat(transactions.commits).isZero();
        assertThat(transactions.rollbacks).isEqualTo(1);
    }

    private ReviewDecisionEvent event(ReviewStatus decision, String rejectReason) {
        return new ReviewDecisionEvent("r1", "a1", "v1", "skill-demo", "测试技能", "1.0.0",
                "publisher", "reviewer", decision, rejectReason);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class EventsConfiguration {
    }

    /** 记录物理提交/回滚次数，验证监听器在提交前参与原事务。 */
    static class CountingTransactionManager extends AbstractPlatformTransactionManager {
        private int commits;
        private int rollbacks;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commits++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbacks++;
        }
    }
}
