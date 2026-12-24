package com.openjiuwen.marketplace.lifecycle;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.openjiuwen.marketplace.service.impl.*;
import com.openjiuwen.common.data.mapper.*;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.publication.VersionLifecycleChangedEvent;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.*;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.event.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 真实DDL、Mapper和Spring事务集成测试；使用内存数据库，提交阶段的审计边界由事务监听器替身提供。 */
class VersionLifecycleDatabaseTest {
    private JdbcTemplate sql;
    private AnnotationConfigApplicationContext context;
    private DataSourceTransactionManager transactions;
    private MarketAssetVersionsServiceImpl versions;
    private VersionLifecycleService lifecycle;
    private TransactionProbe probe;
    private SystemPermissionEvaluator permissions;
    private UsersService users;
    private final ArtifactPrincipal principal = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");

    /** 构建独立数据库及事件上下文，生产资产和版本服务均使用实际Mapper。 */
    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        sql = new JdbcTemplate(source);
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("db/init-ddl.sql"))) root = root.getParent();
        String ddl = Files.readString(Objects.requireNonNull(root).resolve("db/init-ddl.sql"));
        for (String table : List.of("market_assets", "market_asset_versions", "market_asset_files", "audit_logs", "market_group_skill_grants")) {
            var match = Pattern.compile("CREATE TABLE `" + table + "` \\(.*?\\) ENGINE=.*?;", Pattern.DOTALL).matcher(ddl);
            assertThat(match.find()).as("生产DDL包含%s", table).isTrue(); sql.execute(match.group().replace("bigint unsigned", "bigint"));
        }
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(new MybatisConfiguration());
        factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:/mapper/**/*.xml"));
        var sessions = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        var assets = bind(new MarketAssetsServiceImpl(), sessions.getMapper(MarketAssetsMapper.class));
        versions = bind(new MarketAssetVersionsServiceImpl(), sessions.getMapper(MarketAssetVersionsMapper.class));
        transactions = new DataSourceTransactionManager(source); probe = new TransactionProbe(sql);
        context = new AnnotationConfigApplicationContext(); context.register(EventsConfiguration.class);
        context.registerBean(TransactionProbe.class, () -> probe); context.refresh();
        permissions = mock(SystemPermissionEvaluator.class); users = mock(UsersService.class);
        given(users.getById("owner")).willReturn(Users.builder().userId("owner").roleCode("USER").status("active").build());
        lifecycle = new VersionLifecycleService(assets, versions, transactions, context, permissions, users);
        sql.update("""
                INSERT INTO market_assets (asset_id,asset_type,storage_mode,name,display_name,publisher_id,visibility,lifecycle,create_time,update_time)
                VALUES ('a','skill','upload','skill-demo','测试技能','owner','public','published',?,?)
                """, LocalDateTime.of(2026,1,1,0,0), LocalDateTime.of(2026,1,1,0,0));
        insert("v1", "1.0.0", "APPROVED", "success", 1); insert("v2", "1.1.0", "APPROVED", "success", 2);
        sql.update("INSERT INTO market_asset_files (file_id,version_id,path,file_size,file_sha256,content_type,is_icon,create_time) VALUES ('f1','v2','SKILL.md','16',?,'text/markdown',0,?)", "b".repeat(64), LocalDateTime.now());
        sql.update("INSERT INTO market_group_skill_grants (grant_id,group_id,asset_id,version_id,created_by,create_time,update_time) VALUES ('g1','group','a','v2','owner',?,?)", LocalDateTime.now(), LocalDateTime.now());
    }

    /** 关闭上下文和当前用例数据库，不触碰开发环境。 */
    @AfterEach void close() { if (context != null) context.close(); if (sql != null) sql.execute("SHUTDOWN"); }

    /** 仅注入实际Mapper，不替代查询或更新结果。 */
    private <S extends ServiceImpl<?,?>> S bind(S service, Object mapper) { ReflectionTestUtils.setField(service, "baseMapper", mapper); return service; }

    /** 写入带固定创建时间的独立版本，不让版本号数值影响有效版本选择。 */
    private void insert(String id, String version, String moderation, String result, int hour) {
        sql.update("""
                INSERT INTO market_asset_versions (version_id,asset_id,version,changelog,file_path,file_size,artifact_sha256,
                moderation_status,publish_result,review_record_id,created_by,create_time,update_by,update_time)
                VALUES (?,'a',?,'原变更说明',?,1024,?,?,?,'review','owner',?,'reviewer',?)
                """, id, version, "pkg/a/" + version + "/package.zip", "a".repeat(64), moderation, result,
                LocalDateTime.of(2026,1,1,hour,0), LocalDateTime.of(2026,1,1,hour,0));
    }

    /** 以可信作者主体调用生产业务入口，权限角色读取单独隔离。 */
    private VersionLifecycleResponse change(String id, VersionLifecycleStatus status) { return lifecycle.change(principal, new VersionLifecycleRequest(id, status)); }

    /** 下架当前版本后回退旧版本，恢复后按创建时间重新选择；原记录和授权均保留。 */
    @Test void offlineAndRestoreSwitchEffectiveVersionWithoutChangingOtherData() {
        var assetBefore = sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'");
        var versionBefore = new HashMap<>(sql.queryForMap("SELECT * FROM market_asset_versions WHERE version_id='v2'"));
        var offline = change("v2", VersionLifecycleStatus.OFFLINE);
        assertThat(offline.publishResult()).isEqualTo(PublishResult.OFFLINE); assertThat(offline.effectiveVersionId()).isEqualTo("v1"); assertThat(offline.changed()).isTrue();
        assertThat(sql.queryForObject("SELECT update_by FROM market_asset_versions WHERE version_id='v2'", String.class)).isEqualTo("owner");
        var versionAfter = new HashMap<>(sql.queryForMap("SELECT * FROM market_asset_versions WHERE version_id='v2'"));
        for (String key : List.of("PUBLISH_RESULT","UPDATE_BY","UPDATE_TIME")) { versionBefore.remove(key); versionAfter.remove(key); }
        assertThat(versionAfter).isEqualTo(versionBefore);
        assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_files WHERE version_id='v2'", Integer.class)).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT count(*) FROM market_group_skill_grants WHERE version_id='v2'", Integer.class)).isEqualTo(1);
        assertThat(versions.findLatestAvailable(List.of(new AssetVersionScope("a", false, Set.of("v2"))))).isEmpty();
        var restore = change("v2", VersionLifecycleStatus.PUBLISHED);
        assertThat(restore.publishResult()).isEqualTo(PublishResult.SUCCESS); assertThat(restore.effectiveVersionId()).isEqualTo("v2");
        assertThat(sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'")).isEqualTo(assetBefore);
        assertThat(versions.getById("v1").getPublishResult()).isEqualTo("success");
        assertThat(probe.committedIndexes).containsExactly("a", "a");
        assertThat(sql.queryForList("SELECT operation_type FROM audit_logs ORDER BY object_version,operation_type", String.class))
                .containsExactly("version_offline", "version_restore");
        assertThat(sql.queryForList("SELECT operator_id FROM audit_logs", String.class)).containsOnly("owner");
    }

    /** 管理员可操作其他作者的资产，但更新人和审计操作者必须记录管理员本人。 */
    @Test void administratorIsRecordedAsActualOperator() {
        var admin = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("SYSTEM_ADMIN").status("active").build());
        lifecycle.change(admin, new VersionLifecycleRequest("v2", VersionLifecycleStatus.OFFLINE));
        lifecycle.change(admin, new VersionLifecycleRequest("v2", VersionLifecycleStatus.PUBLISHED));
        assertThat(versions.getById("v2").getUpdateBy()).isEqualTo("admin");
        assertThat(sql.queryForList("SELECT operator_id FROM audit_logs", String.class)).containsOnly("admin");
        assertThat(probe.committedIndexes).containsExactly("a", "a");
    }

    /** 普通用户和审核员不能管理他人版本，重复恢复的幂等分支也必须拒绝。 */
    @ParameterizedTest @CsvSource({"USER", "REVIEWER"})
    void nonAuthorCannotChangeOrRepeatAnotherUsersVersion(String role) {
        var other = new ArtifactPrincipal("other", null, ConsumerType.USER, "other");
        given(users.getById("other")).willReturn(Users.builder().userId("other").roleCode(role).status("active").build());
        for (var action : VersionLifecycleStatus.values()) {
            assertThatThrownBy(() -> lifecycle.change(other, new VersionLifecycleRequest("v2", action)))
                    .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        }
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo("success");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 角色每次从共享用户服务读取，管理员降级后不能继续操作其他作者的版本。 */
    @Test void demotedAdministratorCannotRestoreAnotherUsersVersion() {
        var admin = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("SYSTEM_ADMIN").status("active").build());
        lifecycle.change(admin, new VersionLifecycleRequest("v2", VersionLifecycleStatus.OFFLINE));
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("USER").status("active").build());
        assertThatThrownBy(() -> lifecycle.change(admin, new VersionLifecycleRequest("v2", VersionLifecycleStatus.PUBLISHED)))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo("offline");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isEqualTo(1);
        assertThat(probe.committedIndexes).hasSize(1);
    }

    /** 作者身份不豁免账号状态检查，锁内发现停用时版本和事件均不变。 */
    @Test void disabledAuthorCannotChangeVersion() {
        given(users.getById("owner")).willReturn(Users.builder().userId("owner").roleCode("USER").status("disabled").build());
        assertThatThrownBy(() -> change("v2", VersionLifecycleStatus.OFFLINE))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10002));
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo("success");
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 缺少身份或群组密钥不能执行管理，即使直接调用业务服务也不允许匿名变更。 */
    @Test void missingOrGroupIdentityCannotChangeVersion() {
        assertThatThrownBy(() -> lifecycle.change(null, new VersionLifecycleRequest("v2", VersionLifecycleStatus.OFFLINE)))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10002));
        var group = new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner");
        assertThatThrownBy(() -> lifecycle.change(group, new VersionLifecycleRequest("v2", VersionLifecycleStatus.OFFLINE)))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 统一功能权限不足时不变更版本，也不产生审计或索引事件。 */
    @Test void missingManagementPermissionCannotChangeVersion() {
        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(principal, RolePermissions.ASSET_MANAGE_OWN);
        assertThatThrownBy(() -> change("v2", VersionLifecycleStatus.OFFLINE))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo("success");
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 等待资产锁期间权限可能变化，锁内复核失败不能写入版本或审计。 */
    @Test void permissionRevokedBeforeLockedUpdateIsRejected() {
        willDoNothing().willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions)
                .require(principal, RolePermissions.ASSET_MANAGE_OWN);
        assertThatThrownBy(() -> change("v2", VersionLifecycleStatus.OFFLINE))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo("success");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 非当前版本下架不抢占有效版本，最后一个可用版本下架后不隐式下架或删除资产。 */
    @Test void nonEffectiveAndLastVersionHaveCorrectResults() {
        assertThat(change("v1", VersionLifecycleStatus.OFFLINE).effectiveVersionId()).isEqualTo("v2");
        var result = change("v2", VersionLifecycleStatus.OFFLINE);
        assertThat(result.effectiveVersionId()).isNull(); assertThat(result.effectiveVersion()).isNull();
        assertThat(sql.queryForObject("SELECT lifecycle FROM market_assets WHERE asset_id='a'", String.class)).isEqualTo("published");
        assertThat(versions.count()).isEqualTo(2);
    }

    /** 重复相同动作不修改更新时间，也不重复写审计或索引事件。 */
    @Test void repeatedActionsAreIdempotent() {
        assertThat(change("v2", VersionLifecycleStatus.PUBLISHED).changed()).isFalse();
        assertThat(probe.committedIndexes).isEmpty(); assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        change("v2", VersionLifecycleStatus.OFFLINE);
        var before = sql.queryForMap("SELECT * FROM market_asset_versions WHERE version_id='v2'");
        var result = change("v2", VersionLifecycleStatus.OFFLINE);
        assertThat(result.changed()).isFalse(); assertThat(result.effectiveVersionId()).isEqualTo("v1");
        assertThat(sql.queryForMap("SELECT * FROM market_asset_versions WHERE version_id='v2'")).isEqualTo(before);
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isEqualTo(1); assertThat(probe.committedIndexes).hasSize(1);
    }

    /** 不允许借恢复动作绕过审核、发布失败或未知状态。 */
    @ParameterizedTest @CsvSource({"DRAFT,pending", "PENDING,pending", "REJECTED,failed", "APPROVED,failed", "APPROVED,pending", "UNKNOWN,success", "APPROVED,unknown"})
    void invalidVersionStatesCannotBeChanged(String moderation, String result) {
        sql.update("UPDATE market_asset_versions SET moderation_status=?,publish_result=? WHERE version_id='v2'", moderation, result);
        for (var action : VersionLifecycleStatus.values()) {
            assertThatThrownBy(() -> change("v2", action)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        }
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo(result); assertThat(probe.committedIndexes).isEmpty();
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
    }

    /** 资产自身已下架时版本可调整但不重新可见；废弃终态拒绝，草稿资产不允许操作。 */
    @Test void versionRestoreNeverRestoresTheAssetLifecycle() {
        sql.update("UPDATE market_assets SET lifecycle='offline' WHERE asset_id='a'");
        change("v2", VersionLifecycleStatus.OFFLINE);
        assertThat(change("v2", VersionLifecycleStatus.PUBLISHED).effectiveVersionId()).isNull();
        assertThat(sql.queryForObject("SELECT lifecycle FROM market_assets WHERE asset_id='a'", String.class)).isEqualTo("offline");
        sql.update("UPDATE market_assets SET lifecycle='deprecated' WHERE asset_id='a'");
        assertThatThrownBy(() -> change("v2", VersionLifecycleStatus.PUBLISHED)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10012));
        sql.update("UPDATE market_assets SET lifecycle='draft' WHERE asset_id='a'");
        assertThatThrownBy(() -> change("v2", VersionLifecycleStatus.OFFLINE)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
    }

    /** 版本或所属资产不存在时明确404，不发生写入。 */
    @Test void missingVersionOrAssetIs404() {
        assertThatThrownBy(() -> change("missing", VersionLifecycleStatus.OFFLINE)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10004));
        sql.update("DELETE FROM market_assets WHERE asset_id='a'");
        assertThatThrownBy(() -> change("v2", VersionLifecycleStatus.OFFLINE)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10004));
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo("success"); assertThat(probe.committedIndexes).isEmpty();
    }

    /** 审计已写入但提交前失败时，版本和审计一起回滚，提交后索引监听不会执行。 */
    @Test void auditFailureRollsBackVersionAndAuditAndSuppressesIndex() {
        probe.failAudit = true;
        assertThatThrownBy(() -> change("v2", VersionLifecycleStatus.OFFLINE)).isInstanceOf(BizException.class);
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo("success");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero(); assertThat(probe.committedIndexes).isEmpty();
    }

    /** 更新返回false必须回滚且不发布成功事件，不能给调用者返回假成功。 */
    @Test void unsuccessfulUpdateProducesConflictWithoutAudit() {
        var failing = spy(versions); willReturn(false).given(failing).update(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
        ReflectionTestUtils.setField(lifecycle, "versions", failing);
        assertThatThrownBy(() -> change("v2", VersionLifecycleStatus.OFFLINE)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero(); assertThat(probe.committedIndexes).isEmpty();
    }

    /** 并发重复下架只发生一次真实变更，等待锁的请求读取最新状态。 */
    @Test void concurrentSameActionHasOneChangeAndOneAudit() throws Exception {
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        Callable<VersionLifecycleResponse> action = () -> { start.await(); return change("v2", VersionLifecycleStatus.OFFLINE); };
        try { var a = pool.submit(action); var b = pool.submit(action); start.countDown();
            assertThat(List.of(a.get(20, TimeUnit.SECONDS).changed(), b.get(20, TimeUnit.SECONDS).changed())).containsExactlyInAnyOrder(true, false);
        } finally { pool.shutdownNow(); }
        assertThat(versions.getById("v2").getPublishResult()).isEqualTo("offline");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isEqualTo(1); assertThat(probe.committedIndexes).hasSize(1);
    }

    /** 不同版本并发下架仍按资产锁串行，两条状态均保留，不写失效的持久化有效版本指针。 */
    @Test void concurrentDifferentVersionsKeepBothChanges() throws Exception {
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        try {
            var a = pool.submit(() -> { start.await(); return change("v1", VersionLifecycleStatus.OFFLINE); });
            var b = pool.submit(() -> { start.await(); return change("v2", VersionLifecycleStatus.OFFLINE); }); start.countDown();
            assertThat(a.get(20, TimeUnit.SECONDS).changed()).isTrue(); assertThat(b.get(20, TimeUnit.SECONDS).changed()).isTrue();
        } finally { pool.shutdownNow(); }
        assertThat(versions.findLatestAvailable(List.of(new AssetVersionScope("a",true,Set.of())))).isEmpty();
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isEqualTo(2);
    }

    /** 外层事务不能建立旧读快照后调用此编排，锁查询也必须处于实际事务内。 */
    @Test void writeBoundariesRejectAnOuterTransactionAndUnlockedRead() {
        assertThatThrownBy(() -> versions.findForUpdate("v2")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> change("v2", VersionLifecycleStatus.OFFLINE)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Configuration(proxyBeanMethods = false) @EnableTransactionManagement static class EventsConfiguration { }

    /** 隔离治理模块依赖；在真实事务阶段执行SQL，检查提交原子性及索引时机。生产监听器另有独立测试。 */
    static class TransactionProbe {
        private final JdbcTemplate sql;
        private boolean failAudit;
        private final List<String> committedIndexes = new CopyOnWriteArrayList<>();
        TransactionProbe(JdbcTemplate sql) { this.sql = sql; }
        /** 模拟治理写边界，插入之后失败，验证记录确实随状态回滚。 */
        @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
        public void audit(VersionLifecycleChangedEvent event) {
            assertThat(sql.queryForObject("SELECT publish_result FROM market_asset_versions WHERE version_id=?", String.class, event.versionId())).isEqualTo(event.publishResult().getCode());
            sql.update("INSERT INTO audit_logs (audit_id,object_type,object_id,object_version,operation_type,status,operator_id,source,create_time) VALUES (?,'asset',?,?,?,'success',?,'api',?)",
                    UUID.randomUUID().toString(), event.assetId(), event.version(),
                    (event.publishResult() == PublishResult.OFFLINE ? AuditOperationType.VERSION_OFFLINE : AuditOperationType.VERSION_RESTORE).getCode(),
                    event.operatorId(), LocalDateTime.now());
            if (failAudit) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "模拟审计故障");
        }
        /** 仅成功提交的索引事件进入队列。 */
        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        public void index(AssetIndexChangedEvent event) { committedIndexes.addAll(event.assetIds()); }
    }
}
