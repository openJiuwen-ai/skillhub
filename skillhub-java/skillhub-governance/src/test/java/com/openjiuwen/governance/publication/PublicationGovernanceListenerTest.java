package com.openjiuwen.governance.publication;

import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.publication.AssetPublicationSubmittedEvent;
import com.openjiuwen.governance.service.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 使用真实Spring事务事件验证审计和通知的提交、回滚及失败传播。 */
class PublicationGovernanceListenerTest {
    private AnnotationConfigApplicationContext context;
    private AuditLogsService audits;
    private SiteNotificationsService notifications;
    private CountingTransactionManager transactions;

    @BeforeEach void setup() {
        context = new AnnotationConfigApplicationContext();
        audits = mock(AuditLogsService.class); notifications = mock(SiteNotificationsService.class);
        var users = mock(UsersService.class); given(users.getById("publisher")).willReturn(Users.builder().name("测试作者").build());
        transactions = new CountingTransactionManager(); context.register(EventsConfiguration.class);
        context.registerBean("transactionManager", PlatformTransactionManager.class, () -> transactions);
        context.registerBean(AuditLogsService.class, () -> audits); context.registerBean(SiteNotificationsService.class, () -> notifications);
        context.registerBean(UsersService.class, () -> users); context.registerBean(PublicationGovernanceListener.class); context.refresh();
    }
    @AfterEach void close() { context.close(); }
    private AssetPublicationSubmittedEvent event() { return new AssetPublicationSubmittedEvent("a1", "v1", "r1", "publisher", "skill-demo", "测试技能", "1.0.0"); }

    @Test void writesInCommitPhaseWithCorrectGovernanceCodes() {
        given(audits.save(any())).willReturn(true); given(notifications.save(any())).willReturn(true);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            context.publishEvent(event()); then(audits).shouldHaveNoInteractions(); then(notifications).shouldHaveNoInteractions();
        });
        then(audits).should().save(argThat(a -> "asset".equals(a.getObjectType()) && "publish".equals(a.getOperationType()) && "publisher".equals(a.getOperatorId()) && "1.0.0".equals(a.getObjectVersion())));
        then(notifications).should().save(argThat(n -> "publisher".equals(n.getUserId()) && "review".equals(n.getType()) && n.getIsRead() == 0));
        assertThat(transactions.commits).isEqualTo(1); assertThat(transactions.rollbacks).isZero();
    }
    @Test void rolledBackUploadDoesNotEmitAuditOrNotification() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> { context.publishEvent(event()); status.setRollbackOnly(); });
        then(audits).shouldHaveNoInteractions(); then(notifications).shouldHaveNoInteractions();
        assertThat(transactions.commits).isZero(); assertThat(transactions.rollbacks).isEqualTo(1);
    }
    @Test void governanceWriteFailureRejectsOriginalTransaction() {
        given(audits.save(any())).willReturn(false); given(notifications.save(any())).willReturn(true);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> context.publishEvent(event()))).isInstanceOf(BizException.class);
        assertThat(transactions.commits).isZero(); assertThat(transactions.rollbacks).isEqualTo(1);
    }
    @Configuration(proxyBeanMethods = false) @EnableTransactionManagement static class EventsConfiguration { }
    /** 实际SQL回滚由资产数据库测试验证，本测试只隔离物理提交动作。 */
    static class CountingTransactionManager extends AbstractPlatformTransactionManager {
        private int commits; private int rollbacks;
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { commits++; }
        @Override protected void doRollback(DefaultTransactionStatus status) { rollbacks++; }
    }
}
