package com.openjiuwen.marketplace.lifecycle;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.openjiuwen.marketplace.service.impl.*;
import com.openjiuwen.common.data.mapper.*;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.publication.AssetLifecycleChangedEvent;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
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

/** 基于生产DDL、实际Mapper和Spring事务校验资产状态机，不写开发MySQL、Redis或MinIO。 */
class AssetLifecycleDatabaseTest {
    private JdbcTemplate sql;
    private AnnotationConfigApplicationContext context;
    private DataSourceTransactionManager transactions;
    private MarketAssetsServiceImpl assets;
    private AssetLifecycleService lifecycle;
    private VersionLifecycleService versionLifecycle;
    private TransactionProbe probe;
    private SystemPermissionEvaluator permissions;
    private UsersService users;
    private final ArtifactPrincipal principal = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");

    /** 独立创建生产表结构，保留版本、文件及授权，用于验证整体状态变更不会误写关联数据。 */
    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        sql = new JdbcTemplate(source);
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("db/init-ddl.sql"))) root = root.getParent();
        String ddl = Files.readString(Objects.requireNonNull(root).resolve("db/init-ddl.sql"));
        for (String table : List.of("market_assets", "market_asset_versions", "market_asset_files", "audit_logs", "market_group_skill_grants")) {
            var match = Pattern.compile("CREATE TABLE `" + table + "` \\(.*?\\) ENGINE=.*?;", Pattern.DOTALL).matcher(ddl);
            assertThat(match.find()).as("生产DDL包含%s", table).isTrue();
            sql.execute(match.group().replace("bigint unsigned", "bigint"));
        }
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(new MybatisConfiguration());
        factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:/mapper/**/*.xml"));
        var sessions = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        assets = bind(new MarketAssetsServiceImpl(), sessions.getMapper(MarketAssetsMapper.class));
        var versions = bind(new MarketAssetVersionsServiceImpl(), sessions.getMapper(MarketAssetVersionsMapper.class));
        transactions = new DataSourceTransactionManager(source); probe = new TransactionProbe(sql);
        context = new AnnotationConfigApplicationContext(); context.register(EventsConfiguration.class);
        context.registerBean(TransactionProbe.class, () -> probe); context.refresh();
        permissions = mock(SystemPermissionEvaluator.class); users = mock(UsersService.class);
        given(users.getById("owner")).willReturn(Users.builder().userId("owner").roleCode("USER").status("active").build());
        lifecycle = new AssetLifecycleService(assets, versions, transactions, context, permissions, users);
        versionLifecycle = new VersionLifecycleService(assets, versions, transactions, context, mock(SystemPermissionEvaluator.class), users);
        sql.update("""
                INSERT INTO market_assets (asset_id,asset_type,storage_mode,name,display_name,publisher_id,visibility,lifecycle,create_time,update_by,update_time)
                VALUES ('a','skill','upload','skill-demo','测试技能','owner','public','published',?,'owner',?)
                """, LocalDateTime.of(2026,1,1,0,0), LocalDateTime.of(2026,1,1,0,0));
        insert("v1", "2.0.0", "APPROVED", "success", 1);
        insert("v2", "1.1.0", "APPROVED", "offline", 2);
        insert("v3", "1.2.0", "PENDING", "pending", 3);
        sql.update("INSERT INTO market_asset_files (file_id,version_id,path,file_size,file_sha256,content_type,is_icon,create_time) VALUES ('f','v1','SKILL.md',16,?,'text/markdown',0,?)", "b".repeat(64), LocalDateTime.now());
        sql.update("INSERT INTO market_group_skill_grants (grant_id,group_id,asset_id,version_id,created_by,create_time,update_time) VALUES ('g','group','a','v1','owner',?,?)", LocalDateTime.now(), LocalDateTime.now());
    }

    /** 释放临时事件上下文和内存库，保留用户环境及所有测试源码。 */
    @AfterEach void close() { if (context != null) context.close(); if (sql != null) sql.execute("SHUTDOWN"); }

    /** 只绑定生产Mapper，不伪造状态读写结果。 */
    private <S extends ServiceImpl<?,?>> S bind(S service, Object mapper) {
        ReflectionTestUtils.setField(service, "baseMapper", mapper); return service;
    }

    /** 通过固定创建时间控制有效版本顺序，版本号不作为排序依据。 */
    private void insert(String id, String version, String moderation, String result, int hour) {
        sql.update("""
                INSERT INTO market_asset_versions (version_id,asset_id,version,file_path,file_size,artifact_sha256,moderation_status,publish_result,create_time,update_time)
                VALUES (?,'a',?,?,1024,?,?,?,?,?)
                """, id, version, "pkg/a/" + version + "/package.zip", "a".repeat(64), moderation, result,
                LocalDateTime.of(2026,1,1,hour,0), LocalDateTime.of(2026,1,1,hour,0));
    }

    /** 经可信作者身份调用生产编排入口变更整项资产，不信任客户端身份或角色。 */
    private AssetLifecycleResponse change(AssetLifecycleStatus target) {
        return lifecycle.change(principal, new AssetLifecycleRequest("a", target));
    }

    /** 下架及恢复只改变主表生命周期和更新字段，所有版本、文件及授权原样保留。 */
    @Test void offlineAndRestoreKeepVersionsFilesAndGrantsUnchanged() {
        var before = new HashMap<>(sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'"));
        var versions = sql.queryForList("SELECT * FROM market_asset_versions ORDER BY version_id");
        var files = sql.queryForList("SELECT * FROM market_asset_files");
        var grants = sql.queryForList("SELECT * FROM market_group_skill_grants");
        var offline = change(AssetLifecycleStatus.OFFLINE);
        assertThat(offline.previousLifecycle()).isEqualTo(Lifecycle.PUBLISHED);
        assertThat(offline.lifecycle()).isEqualTo(Lifecycle.OFFLINE); assertThat(offline.effectiveVersionId()).isNull();
        var restore = change(AssetLifecycleStatus.PUBLISHED);
        assertThat(restore.previousLifecycle()).isEqualTo(Lifecycle.OFFLINE); assertThat(restore.lifecycle()).isEqualTo(Lifecycle.PUBLISHED);
        assertThat(restore.effectiveVersionId()).isEqualTo("v1"); assertThat(restore.effectiveVersion()).isEqualTo("2.0.0");
        assertThat(sql.queryForObject("SELECT update_by FROM market_assets WHERE asset_id='a'", String.class)).isEqualTo("owner");
        var after = new HashMap<>(sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'"));
        for (String key : List.of("UPDATE_BY", "UPDATE_TIME")) { before.remove(key); after.remove(key); }
        assertThat(after).isEqualTo(before);
        assertThat(sql.queryForList("SELECT * FROM market_asset_versions ORDER BY version_id")).isEqualTo(versions);
        assertThat(sql.queryForList("SELECT * FROM market_asset_files")).isEqualTo(files);
        assertThat(sql.queryForList("SELECT * FROM market_group_skill_grants")).isEqualTo(grants);
        assertThat(sql.queryForList("SELECT operation_type FROM audit_logs ORDER BY operation_type", String.class))
                .containsExactly("asset_offline", "asset_restore");
        assertThat(probe.committedIndexes).containsExactly("a", "a");
        assertThat(sql.queryForList("SELECT operator_id FROM audit_logs", String.class)).containsOnly("owner");
    }

    /** 管理员可以管理其他作者资产的三种动作，更新及审计均记录管理员本人。 */
    @Test void administratorRecordsOwnIdentityForAllActions() {
        var admin = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("SYSTEM_ADMIN").status("active").build());
        for (var target : List.of(AssetLifecycleStatus.OFFLINE, AssetLifecycleStatus.PUBLISHED, AssetLifecycleStatus.DEPRECATED)) {
            assertThat(lifecycle.change(admin, new AssetLifecycleRequest("a", target)).changed()).isTrue();
        }
        assertThat(assets.getById("a").getUpdateBy()).isEqualTo("admin");
        assertThat(sql.queryForList("SELECT operator_id FROM audit_logs", String.class)).containsOnly("admin");
        assertThat(sql.queryForList("SELECT operation_type FROM audit_logs", String.class))
                .containsExactlyInAnyOrder("asset_offline", "asset_restore", "asset_deprecate");
        assertThat(probe.committedIndexes).hasSize(3);
    }

    /** 普通用户及审核员均不能管理他人资产，重复和非法转换分支也必须先拒绝越权。 */
    @ParameterizedTest @CsvSource({"USER", "REVIEWER"})
    void nonAuthorCannotChangeOrRepeatAnotherUsersAsset(String role) {
        var other = new ArtifactPrincipal("other", null, ConsumerType.USER, "other");
        given(users.getById("other")).willReturn(Users.builder().userId("other").roleCode(role).status("active").build());
        for (String previous : List.of("published", "offline", "deprecated")) {
            sql.update("UPDATE market_assets SET lifecycle=? WHERE asset_id='a'", previous);
            for (var target : AssetLifecycleStatus.values()) {
                assertThatThrownBy(() -> lifecycle.change(other, new AssetLifecycleRequest("a", target)))
                        .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
            }
            assertThat(assets.getById("a").getLifecycle()).isEqualTo(previous);
        }
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 管理员降级后不能继续管理其他作者资产，每次均读取共享用户记录的当前角色。 */
    @Test void demotedAdministratorCannotRestoreAsset() {
        var admin = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("SYSTEM_ADMIN").status("active").build());
        lifecycle.change(admin, new AssetLifecycleRequest("a", AssetLifecycleStatus.OFFLINE));
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("USER").status("active").build());
        assertThatThrownBy(() -> lifecycle.change(admin, new AssetLifecycleRequest("a", AssetLifecycleStatus.PUBLISHED)))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(assets.getById("a").getLifecycle()).isEqualTo("offline");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isEqualTo(1);
        assertThat(probe.committedIndexes).hasSize(1);
    }

    /** 锁内发现作者停用时不允许变更，也不产生成功审计或索引事件。 */
    @Test void disabledAuthorCannotChangeLifecycle() {
        given(users.getById("owner")).willReturn(Users.builder().userId("owner").roleCode("USER").status("disabled").build());
        assertThatThrownBy(() -> change(AssetLifecycleStatus.OFFLINE))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10002));
        assertThat(assets.getById("a").getLifecycle()).isEqualTo("published");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 直接调用业务服务也不能用匿名或群组访问密钥绕过登录入口。 */
    @Test void missingOrGroupIdentityCannotChangeLifecycle() {
        for (var identity : Arrays.asList(null, ArtifactPrincipal.anonymous())) {
            assertThatThrownBy(() -> lifecycle.change(identity, new AssetLifecycleRequest("a", AssetLifecycleStatus.OFFLINE)))
                    .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10002));
        }
        var group = new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner");
        assertThatThrownBy(() -> lifecycle.change(group, new AssetLifecycleRequest("a", AssetLifecycleStatus.OFFLINE)))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(assets.getById("a").getLifecycle()).isEqualTo("published");
        then(permissions).shouldHaveNoInteractions(); assertThat(probe.committedIndexes).isEmpty();
    }

    /** 作者也必须具备统一功能权限，缺少权限时状态和审计均保持不变。 */
    @Test void missingManagementPermissionPreventsLifecycleChange() {
        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(principal, RolePermissions.ASSET_MANAGE_OWN);
        assertThatThrownBy(() -> change(AssetLifecycleStatus.OFFLINE))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(assets.getById("a").getLifecycle()).isEqualTo("published");
        then(users).shouldHaveNoInteractions(); assertThat(probe.committedIndexes).isEmpty();
    }

    /** 等待行锁期间权限可能被撤回，锁内复核失败不能写入资产或审计。 */
    @Test void revokedPermissionIsRecheckedUnderAssetLock() {
        willDoNothing().willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions)
                .require(principal, RolePermissions.ASSET_MANAGE_OWN);
        assertThatThrownBy(() -> change(AssetLifecycleStatus.OFFLINE))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(assets.getById("a").getLifecycle()).isEqualTo("published");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 恢复不会绕过审核；没有可用版本仍可恢复资产状态，但不产生对外有效版本。 */
    @Test void restoringWithoutAvailableVersionsDoesNotPublishAVersion() {
        sql.update("UPDATE market_asset_versions SET publish_result='offline' WHERE version_id='v1'");
        change(AssetLifecycleStatus.OFFLINE);
        var result = change(AssetLifecycleStatus.PUBLISHED);
        assertThat(result.effectiveVersionId()).isNull(); assertThat(result.effectiveVersion()).isNull();
        assertThat(result.lifecycle()).isEqualTo(Lifecycle.PUBLISHED);
        assertThat(sql.queryForObject("SELECT moderation_status FROM market_asset_versions WHERE version_id='v3'", String.class)).isEqualTo("PENDING");
        assertThat(sql.queryForObject("SELECT publish_result FROM market_asset_versions WHERE version_id='v1'", String.class)).isEqualTo("offline");
    }

    /** 已废弃保持终态但允许重复废弃；不删除历史和授权，也不产生重复审计及索引事件。 */
    @Test void deprecationIsTerminalAndIdempotent() {
        var result = change(AssetLifecycleStatus.DEPRECATED);
        assertThat(result.changed()).isTrue(); assertThat(result.effectiveVersionId()).isNull();
        var before = sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'");
        assertThat(change(AssetLifecycleStatus.DEPRECATED).changed()).isFalse();
        for (var target : List.of(AssetLifecycleStatus.PUBLISHED, AssetLifecycleStatus.OFFLINE)) {
            assertThatThrownBy(() -> change(target)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        }
        assertThat(sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'")).isEqualTo(before);
        assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_versions", Integer.class)).isEqualTo(3);
        assertThat(sql.queryForObject("SELECT count(*) FROM market_group_skill_grants", Integer.class)).isEqualTo(1);
        assertThat(sql.queryForList("SELECT operation_type FROM audit_logs", String.class)).containsExactly("asset_deprecate");
        assertThat(sql.queryForList("SELECT operator_id FROM audit_logs", String.class)).containsExactly("owner");
        assertThat(probe.committedIndexes).containsExactly("a");
    }

    /** 重复恢复和重复下架不更新时间及审计，也不请求索引重新构建。 */
    @Test void repeatedTargetsDoNotWriteAnything() {
        assertThat(change(AssetLifecycleStatus.PUBLISHED).changed()).isFalse();
        assertThat(probe.committedIndexes).isEmpty();
        change(AssetLifecycleStatus.OFFLINE);
        var before = sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'");
        assertThat(change(AssetLifecycleStatus.OFFLINE).changed()).isFalse();
        assertThat(sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'")).isEqualTo(before);
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isEqualTo(1);
        assertThat(probe.committedIndexes).hasSize(1);
    }

    /** 草稿和未知状态拒绝全部管理动作，下架资产不允许直接废弃。 */
    @ParameterizedTest @CsvSource({"draft,offline", "draft,published", "draft,deprecated", "unknown,offline", "unknown,published", "unknown,deprecated", "offline,deprecated"})
    void invalidTransitionsKeepOriginalState(String previous, String target) {
        sql.update("UPDATE market_assets SET lifecycle=? WHERE asset_id='a'", previous);
        assertThatThrownBy(() -> change(AssetLifecycleStatus.fromCode(target)))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThat(sql.queryForObject("SELECT lifecycle FROM market_assets WHERE asset_id='a'", String.class)).isEqualTo(previous);
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 有效版本沿用统一查询的创建时间与ID倒序，不以版本号或最新审核中版本代替。 */
    @Test void restoreUsesExistingEffectiveVersionOrdering() {
        insert("v4", "0.1.0", "APPROVED", "success", 4);
        insert("v5", "0.0.1", "APPROVED", "success", 4);
        change(AssetLifecycleStatus.OFFLINE);
        assertThat(change(AssetLifecycleStatus.PUBLISHED).effectiveVersionId()).isEqualTo("v5");
    }

    /** 审计在实际SQL执行后失败时整笔事务回滚，索引提交后监听不执行。 */
    @Test void auditFailureRollsBackStateAndAudit() {
        probe.failAudit = true;
        var before = sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'");
        assertThatThrownBy(() -> change(AssetLifecycleStatus.OFFLINE)).isInstanceOf(BizException.class);
        assertThat(sql.queryForMap("SELECT * FROM market_assets WHERE asset_id='a'")).isEqualTo(before);
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 不存在返回404，更新失败返回409，均不写成功审计或索引事件。 */
    @Test void missingAssetAndFailedUpdateAreNotSuccess() {
        assertThatThrownBy(() -> lifecycle.change(principal, new AssetLifecycleRequest("missing", AssetLifecycleStatus.OFFLINE)))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10004));
        var failing = spy(assets); willReturn(false).given(failing).update(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
        ReflectionTestUtils.setField(lifecycle, "assets", failing);
        assertThatThrownBy(() -> change(AssetLifecycleStatus.OFFLINE))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThat(sql.queryForObject("SELECT lifecycle FROM market_assets WHERE asset_id='a'", String.class)).isEqualTo("published");
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isZero();
        assertThat(probe.committedIndexes).isEmpty();
    }

    /** 并发重复下架按同一资产行锁串行，仅一次真实变更和审计。 */
    @Test void concurrentSameActionHasOneChange() throws Exception {
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        Callable<AssetLifecycleResponse> action = () -> { start.await(); return change(AssetLifecycleStatus.OFFLINE); };
        try {
            var a = pool.submit(action); var b = pool.submit(action); start.countDown();
            assertThat(List.of(a.get(20, TimeUnit.SECONDS).changed(), b.get(20, TimeUnit.SECONDS).changed()))
                    .containsExactlyInAnyOrder(true, false);
        } finally { pool.shutdownNow(); }
        assertThat(sql.queryForObject("SELECT count(*) FROM audit_logs", Integer.class)).isEqualTo(1);
        assertThat(probe.committedIndexes).hasSize(1);
    }

    /** 整体下架与版本下架共用资产锁，互不覆盖各自字段；资产恢复不会恢复该版本。 */
    @Test void concurrentVersionChangeDoesNotRestoreTheAssetOrVersion() throws Exception {
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        try {
            var a = pool.submit(() -> { start.await(); return change(AssetLifecycleStatus.OFFLINE); });
            var b = pool.submit(() -> { start.await(); return versionLifecycle.change(
                    new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner"), new VersionLifecycleRequest("v1", VersionLifecycleStatus.OFFLINE)); });
            start.countDown();
            assertThat(a.get(20, TimeUnit.SECONDS).changed()).isTrue(); assertThat(b.get(20, TimeUnit.SECONDS).changed()).isTrue();
        } finally { pool.shutdownNow(); }
        assertThat(sql.queryForObject("SELECT lifecycle FROM market_assets WHERE asset_id='a'", String.class)).isEqualTo("offline");
        assertThat(sql.queryForObject("SELECT publish_result FROM market_asset_versions WHERE version_id='v1'", String.class)).isEqualTo("offline");
        assertThat(change(AssetLifecycleStatus.PUBLISHED).effectiveVersionId()).isNull();
    }

    /** 拒绝加入已有快照事务，禁止无锁写边界；服务内部调用也检查资产ID。 */
    @Test void invalidBoundaryNeverWrites() {
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> change(AssetLifecycleStatus.OFFLINE)))
                .isInstanceOf(IllegalStateException.class);
        for (String id : Arrays.asList(null, " ", "a".repeat(51))) {
            assertThatThrownBy(() -> lifecycle.change(principal, new AssetLifecycleRequest(id, AssetLifecycleStatus.OFFLINE)))
                    .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10001));
        }
        assertThat(probe.committedIndexes).isEmpty();
    }

    @Configuration(proxyBeanMethods = false) @EnableTransactionManagement static class EventsConfiguration { }

    /** 治理依赖以真实事务SQL替身隔离，生产治理监听器另测；索引只记录提交成功的事件。 */
    static class TransactionProbe {
        private final JdbcTemplate sql;
        private boolean failAudit;
        private final List<String> committedIndexes = new CopyOnWriteArrayList<>();
        TransactionProbe(JdbcTemplate sql) { this.sql = sql; }

        /** 在提交前写审计再注入异常，验证状态及记录确实同事务回滚。 */
        @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
        public void audit(AssetLifecycleChangedEvent event) {
            assertThat(sql.queryForObject("SELECT lifecycle FROM market_assets WHERE asset_id=?", String.class, event.assetId()))
                    .isEqualTo(event.lifecycle().getCode());
            String operation = switch (event.lifecycle()) {
                case OFFLINE -> "asset_offline";
                case PUBLISHED -> "asset_restore";
                case DEPRECATED -> "asset_deprecate";
                default -> throw new AssertionError("非法事件");
            };
            sql.update("INSERT INTO audit_logs (audit_id,object_type,object_id,operation_type,status,operator_id,source,create_time) VALUES (?,'asset',?,?,'success',?,'api',?)",
                    UUID.randomUUID().toString(), event.assetId(), operation, event.operatorId(), LocalDateTime.now());
            if (failAudit) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "模拟审计故障");
        }

        /** 回滚事务不能触发提交后索引刷新。 */
        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
        public void index(AssetIndexChangedEvent event) { committedIndexes.addAll(event.assetIds()); }
    }
}
