package com.openjiuwen.iam.access;

import com.openjiuwen.iam.service.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.publication.VersionDeletedEvent;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 授权模块只处理最后版本导致的资产删除，事务失败向原编排传播。 */
class AssetDeletionRelationsListenerTest {
    private AnnotationConfigApplicationContext context;
    private MarketGroupSkillGrantsService grants;
    private MarketGroupAssetApprovalsService approvals;
    private TestTransactions tx;

    /** 使用真实事务事件，不依赖资产模块实现。 */
    @BeforeEach void setup() {
        grants=mock(MarketGroupSkillGrantsService.class); approvals=mock(MarketGroupAssetApprovalsService.class); tx=new TestTransactions();
        context=new AnnotationConfigApplicationContext(); context.register(EventsConfiguration.class);
        context.registerBean(MarketGroupSkillGrantsService.class,()->grants); context.registerBean(MarketGroupAssetApprovalsService.class,()->approvals);
        context.registerBean(AssetDeletionRelationsListener.class); context.refresh();
    }
    /** 关闭本用例监听器。 */
    @AfterEach void close() { context.close(); }
    /** 事件不含客户端角色或凭据。 */
    private VersionDeletedEvent event(boolean last) { return new VersionDeletedEvent("a","v","demo","测试资产","1.0.0",last,null); }

    /** 普通版本删除按设计保留版本授权，不能顺手删资产级关系。 */
    @Test void partialVersionDeletionKeepsGrantsAndApprovals() {
        new TransactionTemplate(tx).executeWithoutResult(status->context.publishEvent(event(false)));
        then(grants).shouldHaveNoInteractions(); then(approvals).shouldHaveNoInteractions();
    }

    /** 最后版本的关系清理在提交前执行，不提前提交私有表。 */
    @Test void lastVersionCleansOwnedRelationsAtCommit() {
        new TransactionTemplate(tx).executeWithoutResult(status->{ context.publishEvent(event(true)); then(grants).shouldHaveNoInteractions(); });
        then(grants).should().remove(any()); then(approvals).should().remove(any()); assertThat(tx.commits).isEqualTo(1);
    }

    /** 关系仍有残留时阻止原事务提交，不能默默保留指向已删除资产的授权。 */
    @Test void remainingRelationsRejectCommit() {
        given(grants.count(any())).willReturn(1L);
        assertThatThrownBy(()->new TransactionTemplate(tx).executeWithoutResult(status->context.publishEvent(event(true)))).isInstanceOf(BizException.class);
        assertThat(tx.commits).isZero(); assertThat(tx.rollbacks).isEqualTo(1);
    }

    /** 回滚不执行成功清理。 */
    @Test void rollbackSkipsRelationCleanup() {
        new TransactionTemplate(tx).executeWithoutResult(status->{context.publishEvent(event(true));status.setRollbackOnly();});
        then(grants).shouldHaveNoInteractions(); then(approvals).shouldHaveNoInteractions();
    }

    @Configuration(proxyBeanMethods=false) @EnableTransactionManagement static class EventsConfiguration { }
    /** 物理提交替身；实际SQL原子性在资产数据库用例验证。 */
    static class TestTransactions extends AbstractPlatformTransactionManager {
        private int commits; private int rollbacks;
        @Override protected Object doGetTransaction(){return new Object();}
        @Override protected void doBegin(Object transaction,TransactionDefinition definition){}
        @Override protected void doCommit(DefaultTransactionStatus status){commits++;}
        @Override protected void doRollback(DefaultTransactionStatus status){rollbacks++;}
    }
}
