package com.openjiuwen.governance.publication;

import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.publication.VersionDeletedEvent;
import com.openjiuwen.governance.service.AuditLogsService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.*;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 删除审计保留删除前快照和可信操作者；后台清理保留系统来源，失败传播至原事务。 */
class VersionDeleteAuditListenerTest {
    private AnnotationConfigApplicationContext context;
    private AuditLogsService audits;
    private UsersService users;
    private TestTransactions tx;

    /** 不启动真实用户、SQL或对象存储连接。 */
    @BeforeEach void setup() {
        audits=mock(AuditLogsService.class); users=mock(UsersService.class); tx=new TestTransactions();
        context=new AnnotationConfigApplicationContext(); context.register(EventsConfiguration.class);
        context.registerBean(AuditLogsService.class,()->audits); context.registerBean(UsersService.class,()->users);
        context.registerBean(VersionDeleteAuditListener.class); context.refresh();
    }
    /** 释放上下文。 */
    @AfterEach void close(){context.close();}
    /** 已删除目标仍通过快照留痕。 */
    private VersionDeletedEvent event(){return new VersionDeletedEvent("a","v","demo","已删除资产","1.0.0",true,null);}

    /** 兼容历史空身份事件，只有提交前才写独立审计，不查询已删除资产或伪造操作者。 */
    @Test void persistsSnapshotWithNullOperatorBeforeCommit() {
        given(audits.save(any())).willReturn(true);
        new TransactionTemplate(tx).executeWithoutResult(status->{context.publishEvent(event());then(audits).shouldHaveNoInteractions();});
        then(audits).should().save(argThat(a->"a".equals(a.getObjectId())&&"已删除资产".equals(a.getObjectName())
                &&"1.0.0".equals(a.getObjectVersion())&&"version_delete".equals(a.getOperationType())&&"api".equals(a.getSource())&&a.getOperatorId()==null));
        then(users).shouldHaveNoInteractions(); assertThat(tx.commits).isEqualTo(1);
    }

    /** 作者或管理员删除均按可信事件中的实际登录者记录身份，由用户表补全名称。 */
    @ParameterizedTest @ValueSource(strings = {"author", "admin"})
    void deletionAuditRecordsTrustedOperator(String operator) {
        given(audits.save(any())).willReturn(true);
        given(users.getById(operator)).willReturn(Users.builder().userId(operator).name("真实操作者").build());
        new TransactionTemplate(tx).executeWithoutResult(status -> context.publishEvent(
                new VersionDeletedEvent("a", "v", "demo", "已删除资产", "1.0.0", true, operator)));
        then(audits).should().save(argThat(a -> "version_delete".equals(a.getOperationType()) && "api".equals(a.getSource())
                && operator.equals(a.getOperatorId()) && "真实操作者".equals(a.getOperatorName())));
        assertThat(tx.commits).isEqualTo(1);
    }

    /** 审计失败使原删除事务回滚。 */
    @Test void auditFailureRejectsDeletionCommit() {
        given(audits.save(any())).willReturn(false);
        assertThatThrownBy(()->new TransactionTemplate(tx).executeWithoutResult(status->context.publishEvent(event()))).isInstanceOf(BizException.class);
        assertThat(tx.commits).isZero(); assertThat(tx.rollbacks).isEqualTo(1);
    }

    /** 业务回滚不写成功删除记录。 */
    @Test void rollbackSkipsSuccessAudit() {
        new TransactionTemplate(tx).executeWithoutResult(status->{context.publishEvent(event());status.setRollbackOnly();});
        then(audits).shouldHaveNoInteractions();
    }

    /** 后台草稿清理使用独立动作和system来源，不查询用户或伪造发布者身份。 */
    @Test void draftCleanupUsesSystemSourceAndAction() {
        given(audits.save(any())).willReturn(true);
        new TransactionTemplate(tx).executeWithoutResult(status -> context.publishEvent(
                new VersionDeletedEvent("a", "v", "demo", "过期草稿", "1.0.0", false, null, true)));
        then(audits).should().save(argThat(a -> "draft_cleanup".equals(a.getOperationType()) && "system".equals(a.getSource())
                && a.getOperatorId() == null && a.getOperatorName() == null));
        then(users).shouldHaveNoInteractions();
    }

    /** 内部事件也不能将后台任务伪装成某位用户的操作。 */
    @Test void draftCleanupCannotImpersonatePublisher() {
        assertThatThrownBy(() -> new TransactionTemplate(tx).executeWithoutResult(status -> context.publishEvent(
                new VersionDeletedEvent("a", "v", "demo", "过期草稿", "1.0.0", false, "owner", true))))
                .isInstanceOf(BizException.class);
        then(audits).shouldHaveNoInteractions(); then(users).shouldHaveNoInteractions();
    }

    @Configuration(proxyBeanMethods=false) @EnableTransactionManagement static class EventsConfiguration { }
    /** 物理提交替身。 */
    static class TestTransactions extends AbstractPlatformTransactionManager {
        private int commits; private int rollbacks;
        @Override protected Object doGetTransaction(){return new Object();}
        @Override protected void doBegin(Object transaction,TransactionDefinition definition){}
        @Override protected void doCommit(DefaultTransactionStatus status){commits++;}
        @Override protected void doRollback(DefaultTransactionStatus status){rollbacks++;}
    }
}
