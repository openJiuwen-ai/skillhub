package com.openjiuwen.governance.publication;

import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.PublishResult;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.publication.VersionLifecycleChangedEvent;
import com.openjiuwen.governance.service.AuditLogsService;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 生产治理监听器的事务阶段与审计字段测试，不依赖资产业务模块或真实用户。 */
class VersionLifecycleAuditListenerTest {
    private AnnotationConfigApplicationContext context;
    private AuditLogsService audits;
    private UsersService users;
    private CountingTransactions transactions;

    /** 仅隔离物理事务提交及表级写入，事件分发和生产监听器保持真实。 */
    @BeforeEach void setup() {
        audits = mock(AuditLogsService.class); users = mock(UsersService.class); transactions = new CountingTransactions();
        context = new AnnotationConfigApplicationContext(); context.register(EventsConfiguration.class);
        context.registerBean(AuditLogsService.class, () -> audits); context.registerBean(UsersService.class, () -> users);
        context.registerBean(VersionLifecycleAuditListener.class); context.refresh();
    }

    /** 释放用例事件监听器。 */
    @AfterEach void close() { context.close(); }

    /** 构造只含快照及可信身份的内部事件，空身份用于验证历史事件兼容。 */
    private VersionLifecycleChangedEvent event(PublishResult previous, PublishResult target, String operator) {
        return new VersionLifecycleChangedEvent("a", "v", "skill-demo", "测试技能", "1.0.0", previous, target, operator);
    }

    /** 历史空身份事件仍可留痕，但不能伪造操作者或查询发布者替代；当前接口只发送可信登录身份。 */
    @Test void offlineAuditUsesExplicitActionAndNullIdentityAtCommit() {
        given(audits.save(any())).willReturn(true);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            context.publishEvent(event(PublishResult.SUCCESS, PublishResult.OFFLINE, null)); then(audits).shouldHaveNoInteractions();
        });
        then(audits).should().save(argThat(a -> "asset".equals(a.getObjectType()) && "a".equals(a.getObjectId())
                && "测试技能".equals(a.getObjectName()) && "skill-demo".equals(a.getObjectPackage()) && "1.0.0".equals(a.getObjectVersion())
                && "version_offline".equals(a.getOperationType()) && "success".equals(a.getStatus()) && "api".equals(a.getSource())
                && a.getOperatorId() == null && a.getOperatorName() == null));
        then(users).shouldHaveNoInteractions(); assertThat(transactions.commits).isEqualTo(1);
    }

    /** 从用户表补全真实操作者名称，不使用客户端提供的名称。 */
    @Test void restoreAuditCanResolveTrustedOperator() {
        given(audits.save(any())).willReturn(true); given(users.getById("admin")).willReturn(Users.builder().name("管理员").build());
        new TransactionTemplate(transactions).executeWithoutResult(status -> context.publishEvent(event(PublishResult.OFFLINE, PublishResult.SUCCESS, "admin")));
        then(audits).should().save(argThat(a -> "version_restore".equals(a.getOperationType()) && "admin".equals(a.getOperatorId()) && "管理员".equals(a.getOperatorName())));
    }

    /** 作者下架版本时也保留本人身份，审计不会用资产发布者字段替代事件中的操作者。 */
    @Test void offlineAuditRecordsTrustedAuthor() {
        given(audits.save(any())).willReturn(true);
        given(users.getById("author")).willReturn(Users.builder().userId("author").name("作者").build());
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                context.publishEvent(event(PublishResult.SUCCESS, PublishResult.OFFLINE, "author")));
        then(audits).should().save(argThat(a -> "version_offline".equals(a.getOperationType())
                && "author".equals(a.getOperatorId()) && "作者".equals(a.getOperatorName())));
    }

    /** 版本事务回滚时审计监听器不写成功记录。 */
    @Test void rollbackDoesNotWriteAudit() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> { context.publishEvent(event(PublishResult.SUCCESS, PublishResult.OFFLINE, null)); status.setRollbackOnly(); });
        then(audits).shouldHaveNoInteractions(); assertThat(transactions.rollbacks).isEqualTo(1);
    }

    /** 审计写入返回失败时拒绝提交，不能只改状态而丢失审计。 */
    @Test void auditFailureRejectsCommit() {
        given(audits.save(any())).willReturn(false);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> context.publishEvent(event(PublishResult.SUCCESS, PublishResult.OFFLINE, null))))
                .isInstanceOf(BizException.class);
        assertThat(transactions.commits).isZero(); assertThat(transactions.rollbacks).isEqualTo(1);
    }

    /** 不接受伪装为状态变更的重复或越过发布失败状态的事件。 */
    @Test void illegalTransitionCannotBecomeSuccessAudit() {
        for (var previous : new PublishResult[]{PublishResult.OFFLINE, PublishResult.FAILED}) {
            assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> context.publishEvent(event(previous, PublishResult.OFFLINE, null))))
                    .isInstanceOf(BizException.class);
        }
        then(audits).shouldHaveNoInteractions();
    }

    @Configuration(proxyBeanMethods = false) @EnableTransactionManagement static class EventsConfiguration { }

    /** 只统计物理提交次数，数据库回滚由资产模块的真实SQL用例验证。 */
    static class CountingTransactions extends AbstractPlatformTransactionManager {
        private int commits;
        private int rollbacks;
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { commits++; }
        @Override protected void doRollback(DefaultTransactionStatus status) { rollbacks++; }
    }
}
