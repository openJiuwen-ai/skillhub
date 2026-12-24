package com.openjiuwen.governance.publication;

import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.publication.AssetLifecycleChangedEvent;
import com.openjiuwen.governance.service.AuditLogsService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.*;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 检查生产资产审计监听器的事务阶段、动作及身份字段，不依赖资产业务模块。 */
class AssetLifecycleAuditListenerTest {
    private AnnotationConfigApplicationContext context;
    private AuditLogsService audits;
    private UsersService users;
    private CountingTransactions transactions;

    /** 事件分发和监听器保持真实，仅替代物理事务及表级写入。 */
    @BeforeEach void setup() {
        audits = mock(AuditLogsService.class); users = mock(UsersService.class); transactions = new CountingTransactions();
        context = new AnnotationConfigApplicationContext(); context.register(EventsConfiguration.class);
        context.registerBean(AuditLogsService.class, () -> audits); context.registerBean(UsersService.class, () -> users);
        context.registerBean(AssetLifecycleAuditListener.class); context.refresh();
    }

    /** 释放临时事件监听上下文。 */
    @AfterEach void close() { context.close(); }

    /** 构造只携带资产快照和可信操作者的内部事件。 */
    private AssetLifecycleChangedEvent event(Lifecycle previous, Lifecycle target, String operator) {
        return new AssetLifecycleChangedEvent("a", "skill-demo", "测试技能", previous, target, operator);
    }

    /** 三种真实动作均在提交前记录明确编码和可信作者身份，不伪造单一版本归属。 */
    @ParameterizedTest @CsvSource({"published,offline,asset_offline", "offline,published,asset_restore", "published,deprecated,asset_deprecate"})
    void legalActionsWriteAuditAtCommit(String previous, String target, String operation) {
        given(audits.save(any())).willReturn(true);
        given(users.getById("author")).willReturn(Users.builder().userId("author").name("作者").build());
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            context.publishEvent(event(Lifecycle.fromCode(previous), Lifecycle.fromCode(target), "author"));
            then(audits).shouldHaveNoInteractions();
        });
        then(audits).should().save(argThat(a -> "asset".equals(a.getObjectType()) && "a".equals(a.getObjectId())
                && "测试技能".equals(a.getObjectName()) && "skill-demo".equals(a.getObjectPackage()) && a.getObjectVersion() == null
                && operation.equals(a.getOperationType()) && "success".equals(a.getStatus()) && "api".equals(a.getSource())
                && a.getAuditId() != null && a.getCreateTime() != null && "author".equals(a.getOperatorId()) && "作者".equals(a.getOperatorName())));
        assertThat(transactions.commits).isEqualTo(1);
    }

    /** 管理员操作时通过可信ID查询本人名称，不能使用客户端名称或资产作者冒充操作者。 */
    @Test void trustedOperatorResolvesNameFromUserService() {
        given(audits.save(any())).willReturn(true);
        given(users.getById("admin")).willReturn(Users.builder().name("管理员").build());
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                context.publishEvent(event(Lifecycle.OFFLINE, Lifecycle.PUBLISHED, "admin")));
        then(audits).should().save(argThat(a -> "admin".equals(a.getOperatorId()) && "管理员".equals(a.getOperatorName())));
    }

    /** 业务事务回滚后不写成功审计。 */
    @Test void rolledBackTransactionDoesNotWriteAudit() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            context.publishEvent(event(Lifecycle.PUBLISHED, Lifecycle.OFFLINE, null)); status.setRollbackOnly();
        });
        then(audits).shouldHaveNoInteractions(); assertThat(transactions.rollbacks).isEqualTo(1);
    }

    /** 表级写入返回false或抛错均阻断物理提交，不允许状态成功但审计丢失。 */
    @Test void failedAuditRejectsCommit() {
        given(audits.save(any())).willReturn(false).willThrow(new IllegalStateException("模拟数据库故障"));
        for (Class<? extends RuntimeException> failure : java.util.List.of(BizException.class, IllegalStateException.class)) {
            assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status ->
                    context.publishEvent(event(Lifecycle.PUBLISHED, Lifecycle.OFFLINE, null)))).isInstanceOf(failure);
        }
        assertThat(transactions.commits).isZero(); assertThat(transactions.rollbacks).isEqualTo(2);
    }

    /** 重复、草稿及终态越迁事件均不能伪装为成功审计。 */
    @ParameterizedTest @CsvSource({"published,published", "offline,offline", "deprecated,deprecated", "draft,published", "draft,offline", "draft,deprecated", "offline,deprecated", "deprecated,published", "deprecated,offline"})
    void invalidEventCannotProduceSuccessAudit(String previous, String target) {
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status ->
                context.publishEvent(event(Lifecycle.fromCode(previous), Lifecycle.fromCode(target), null))))
                .isInstanceOf(BizException.class);
        then(audits).shouldHaveNoInteractions(); then(users).shouldHaveNoInteractions();
        assertThat(transactions.commits).isZero();
    }

    @Configuration(proxyBeanMethods = false) @EnableTransactionManagement static class EventsConfiguration { }

    /** 统计物理事务提交及回滚，实际SQL回滚另由资产模块内存数据库测试覆盖。 */
    static class CountingTransactions extends AbstractPlatformTransactionManager {
        private int commits;
        private int rollbacks;
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { commits++; }
        @Override protected void doRollback(DefaultTransactionStatus status) { rollbacks++; }
    }
}
