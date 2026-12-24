package com.openjiuwen.starter;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.mapper.*;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.redis.RedisTtl;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.storage.*;
import com.openjiuwen.common.trace.TraceTaskDecorator;
import com.openjiuwen.distribution.search.index.*;
import com.openjiuwen.governance.mapper.AuditLogsMapper;
import com.openjiuwen.governance.publication.AssetDeleteAuditListener;
import com.openjiuwen.governance.service.impl.AuditLogsServiceImpl;
import com.openjiuwen.iam.access.AssetDeletionRelationsListener;
import com.openjiuwen.iam.access.SystemPermissionService;
import com.openjiuwen.iam.mapper.MarketGroupAssetApprovalsMapper;
import com.openjiuwen.iam.mapper.MarketGroupSkillGrantsMapper;
import com.openjiuwen.iam.service.impl.MarketGroupAssetApprovalsServiceImpl;
import com.openjiuwen.iam.service.impl.MarketGroupSkillGrantsServiceImpl;
import com.openjiuwen.iam.service.impl.UsersServiceImpl;
import com.openjiuwen.marketplace.lifecycle.AssetDeleteRequest;
import com.openjiuwen.marketplace.lifecycle.VersionDeleteService;
import com.openjiuwen.marketplace.mapper.*;
import com.openjiuwen.marketplace.service.impl.*;
import com.openjiuwen.marketplace.storage.ArtifactStorageService;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.*;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 真实MyBatis及跨模块事务监听器验证整体删除；只替换Redis、S3和索引客户端，不连接开发服务。 */
class AssetDeleteTransactionIntegrationTest {
    private JdbcTemplate sql;
    private SqlSessionTemplate sessions;
    private AnnotationConfigApplicationContext context;
    private VersionDeleteService deletion;
    private MarketAssetVersionsServiceImpl versions;
    private StorageDeletionQueue queue;
    private StorageService storage;
    private RedisClient redis;
    private IndexMaintenance maintenance;
    private final ArtifactPrincipal owner = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");

    /** 每个用例使用独立生产DDL内存库，实际IAM关系清理和治理审计加入删除事务。 */
    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource(); source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        sql = new JdbcTemplate(source);
        Path root = Path.of("").toAbsolutePath(); while (root != null && !Files.exists(root.resolve("db/init-ddl.sql"))) root = root.getParent();
        String ddl = Files.readString(Objects.requireNonNull(root).resolve("db/init-ddl.sql"));
        for (String table : List.of("users", "market_assets", "market_asset_versions", "market_asset_files", "market_asset_scans", "market_review_records",
                "market_reviews", "market_feedbacks", "market_asset_likes", "market_asset_stars", "git_sources", "audit_logs",
                "market_group_skill_grants", "market_group_asset_approvals", "market_review_history_snapshots", "download_events", "view_events")) {
            var match = Pattern.compile("CREATE TABLE `" + table + "` \\(.*?\\) ENGINE=.*?;", Pattern.DOTALL).matcher(ddl);
            assertThat(match.find()).as(table).isTrue();
            sql.execute(match.group().replace("bigint unsigned", "bigint").replaceAll("KEY `([^`]+)`", "KEY `" + table + "_$1`"));
        }
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(new MybatisConfiguration());
        factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:/mapper/**/*.xml"));
        sessions = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        var assets = bind(new MarketAssetsServiceImpl(), MarketAssetsMapper.class);
        versions = bind(new MarketAssetVersionsServiceImpl(), MarketAssetVersionsMapper.class);
        var users = bind(new UsersServiceImpl(), UsersMapper.class);
        var grants = bind(new MarketGroupSkillGrantsServiceImpl(), MarketGroupSkillGrantsMapper.class);
        var approvals = bind(new MarketGroupAssetApprovalsServiceImpl(), MarketGroupAssetApprovalsMapper.class);
        var audits = bind(new AuditLogsServiceImpl(), AuditLogsMapper.class);
        queue = mock(StorageDeletionQueue.class); storage = mock(StorageService.class); redis = mock(RedisClient.class);
        given(queue.enqueue(anyString(), any())).willAnswer(call -> ((Instant) call.getArgument(1)).plus(StorageDeletionQueue.RETENTION));
        context = new AnnotationConfigApplicationContext(); context.register(EventConfiguration.class);
        context.registerBean(AssetDeletionRelationsListener.class, () -> new AssetDeletionRelationsListener(grants, approvals));
        context.registerBean(AssetDeleteAuditListener.class, () -> new AssetDeleteAuditListener(audits, users));
        // 使用生产AFTER_COMMIT监听器验证只在提交后入队，不启动其定时扫描或连接向量服务。
        maintenance = new IndexMaintenance(redis, mock(IndexSnapshotStore.class), mock(AssetIndexBuildService.class), new TraceTaskDecorator());
        context.getBeanFactory().registerSingleton("maintenance", maintenance); context.refresh();
        deletion = new VersionDeleteService(assets, versions, bind(new MarketAssetFilesServiceImpl(), MarketAssetFilesMapper.class),
                bind(new MarketAssetScansServiceImpl(), MarketAssetScansMapper.class), bind(new MarketReviewRecordsServiceImpl(), MarketReviewRecordsMapper.class),
                bind(new MarketReviewsServiceImpl(), MarketReviewsMapper.class), bind(new MarketFeedbacksServiceImpl(), MarketFeedbacksMapper.class),
                bind(new MarketAssetLikesServiceImpl(), MarketAssetLikesMapper.class), bind(new MarketAssetStarsServiceImpl(), MarketAssetStarsMapper.class),
                bind(new GitSourcesServiceImpl(), GitSourcesMapper.class), new ArtifactStorageService(storage, new StorageProperties(), versions, queue),
                new DataSourceTransactionManager(source), context, new SystemPermissionService(users), users);
        users.save(Users.builder().userId("owner").provider("github").providerUserId("1").login("owner-login").name("真实作者")
                .roleCode("USER").status("active").createTime(java.time.LocalDateTime.now()).updateTime(java.time.LocalDateTime.now()).build());
        users.save(Users.builder().userId("other").provider("github").providerUserId("2").login("other-login").name("其他用户")
                .roleCode("USER").status("active").createTime(java.time.LocalDateTime.now()).updateTime(java.time.LocalDateTime.now()).build());
        sql.update("INSERT INTO market_assets(asset_id,asset_type,storage_mode,name,display_name,publisher_id,lifecycle,create_time,update_time) VALUES('a','skill','upload','demo','待删除资产','owner','deprecated',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        addVersion("v1", "1.0.0"); addVersion("v2", "1.1.0");
        sql.update("INSERT INTO market_asset_files(file_id,version_id,path,create_time) VALUES('f1','v1','SKILL.md',CURRENT_TIMESTAMP),('f2','v2','SKILL.md',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_asset_scans(scan_id,asset_id,version_id,status,create_time) VALUES('s','a','v2','done',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_review_records(review_record_id,asset_id,version_id,status,create_time,update_time) VALUES('r','a','v2','approved',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_group_skill_grants(grant_id,group_id,asset_id,created_by,create_time,update_time) VALUES('g1','g','a','owner',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_group_asset_approvals(approval_id,group_id,asset_id,version_id,applicant_id,create_time) VALUES('ap','g','a','v1','owner',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_reviews(review_id,asset_id,user_id,score,create_time,update_time) VALUES('rating','a','other',5,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_feedbacks(feedback_id,asset_id,user_id,create_time,update_time) VALUES('feedback','a','other',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_asset_likes(like_id,asset_id,user_id,create_time) VALUES('like','a','other',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_asset_stars(star_id,asset_id,user_id,create_time) VALUES('star','a','other',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO download_events(download_event_id,asset_id,version_id,create_time) VALUES('d','a','v1',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO view_events(view_event_id,asset_id,create_time) VALUES('view','a',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_review_history_snapshots(snapshot_id,review_record_id,asset_id,asset_name,asset_type,version,publisher_name,status,reviewed_at,submit_time,update_time,detail_json,snapshot_time) VALUES('snapshot','r','a','待删除资产','skill','1.1.0','真实作者','approved',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,'{}',CURRENT_TIMESTAMP)");
    }

    /** 绑定归属模块的真实Mapper；starter测试允许装配多个业务模块，生产模块不增加互相依赖。 */
    private <S extends ServiceImpl<?, ?>> S bind(S target, Class<?> mapper) {
        ReflectionTestUtils.setField(target, "baseMapper", sessions.getMapper(mapper)); return target;
    }

    /** 构造兼容现有MinIO路径规范的实际版本记录。 */
    private void addVersion(String id, String number) {
        sql.update("INSERT INTO market_asset_versions(version_id,asset_id,version,file_path,file_size,artifact_sha256,moderation_status,publish_result,create_time,update_time) VALUES(?,'a',?,?,100,?,'APPROVED','success',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                id, number, "pkg/a/" + number + "/package.zip", "a".repeat(64));
    }

    /** 只供固定测试表名使用，不接收任何请求参数。 */
    private long count(String table) { return sql.queryForObject("SELECT COUNT(*) FROM " + table, Long.class); }

    /** 所有表和数据随本用例销毁，不在开发库留下删除或索引测试数据。 */
    @AfterEach void close() {
        if (context != null) context.close(); if (maintenance != null) maintenance.close();
        if (sql != null) sql.execute("SHUTDOWN");
    }

    /** 真正跨模块清理与审计同事务提交，提交后才安排索引清理，存储只登记七天延迟任务。 */
    @Test void deletesAllVersionsAndRelationsButRetainsIndependentHistory() {
        var result = deletion.deleteAsset(owner, new AssetDeleteRequest("a"));
        assertThat(result.deleted()).isTrue(); assertThat(result.deletedVersionCount()).isEqualTo(2);
        assertThat(result.storageCleanupScheduled()).isTrue(); assertThat(result.storageCleanupAfter()).isNotNull();
        for (String table : List.of("market_assets", "market_asset_versions", "market_asset_files", "market_asset_scans", "market_review_records",
                "market_reviews", "market_feedbacks", "market_asset_likes", "market_asset_stars", "market_group_skill_grants", "market_group_asset_approvals")) {
            assertThat(count(table)).as(table).isZero();
        }
        assertThat(count("market_review_history_snapshots")).isEqualTo(1); assertThat(count("download_events")).isEqualTo(1);
        assertThat(count("view_events")).isEqualTo(1); assertThat(count("users")).isEqualTo(2);
        assertThat(sql.queryForMap("SELECT operation_type,operator_id,operator_name FROM audit_logs"))
                .containsEntry("OPERATION_TYPE", "asset_delete").containsEntry("OPERATOR_ID", "owner").containsEntry("OPERATOR_NAME", "真实作者");
        then(queue).should(times(2)).enqueue(anyString(), any()); then(storage).shouldHaveNoInteractions();
        then(redis).should().schedule(anyString(), startsWith("a."), anyLong(), eq(RedisTtl.SEVEN_DAYS));
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(BizException.class);
    }

    /** 零版本资产也能清理授权并写入资产审计，不伪造版本事件或对象任务。 */
    @Test void deletesDeprecatedAssetWithoutVersions() {
        sql.update("DELETE FROM market_asset_files"); sql.update("DELETE FROM market_asset_versions");
        var result = deletion.deleteAsset(owner, new AssetDeleteRequest("a"));
        assertThat(result.deletedVersionCount()).isZero(); assertThat(result.storageCleanupScheduled()).isFalse();
        assertThat(result.storageCleanupAfter()).isNull(); assertThat(count("market_group_skill_grants")).isZero();
        then(queue).shouldHaveNoInteractions();
    }

    /** 第二个对象登记失败须回滚先前已删除的版本、文件和所有关联，不发送索引任务。 */
    @Test void queueFailureRollsBackEveryVersion() {
        willAnswer(call -> ((Instant) call.getArgument(1)).plus(StorageDeletionQueue.RETENTION))
                .willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE)).given(queue).enqueue(anyString(), any());
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(BizException.class);
        assertThat(count("market_assets")).isEqualTo(1); assertThat(count("market_asset_versions")).isEqualTo(2);
        assertThat(count("market_asset_files")).isEqualTo(2); assertThat(count("market_group_skill_grants")).isEqualTo(1);
        assertThat(count("audit_logs")).isZero(); then(redis).shouldHaveNoInteractions(); then(storage).shouldHaveNoInteractions();
    }

    /** 治理审计的真实SQL写入失败，使资产、版本和IAM清理一起回滚。 */
    @Test void auditFailureRollsBackAssetAndIamRelations() {
        sql.execute("ALTER TABLE audit_logs ADD CONSTRAINT reject_asset_delete CHECK(operation_type <> 'asset_delete')");
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(RuntimeException.class);
        assertThat(count("market_assets")).isEqualTo(1); assertThat(count("market_asset_versions")).isEqualTo(2);
        assertThat(count("market_asset_files")).isEqualTo(2); assertThat(count("market_group_skill_grants")).isEqualTo(1);
        assertThat(count("market_group_asset_approvals")).isEqualTo(1); then(redis).shouldHaveNoInteractions();
    }

    /** 真实IAM关系删除失败时，无论监听器执行顺序如何都不能保留部分数据库提交。 */
    @Test void relationFailureRejectsEntireCommit() {
        sql.execute("ALTER TABLE market_group_skill_grants RENAME TO unavailable_grants");
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(RuntimeException.class);
        assertThat(count("market_assets")).isEqualTo(1); assertThat(count("market_asset_versions")).isEqualTo(2);
        assertThat(count("market_asset_files")).isEqualTo(2); assertThat(count("unavailable_grants")).isEqualTo(1);
        assertThat(count("audit_logs")).isZero(); then(redis).shouldHaveNoInteractions();
    }

    /** 只有作者及当前系统管理员可删除，角色或账号状态变化在业务边界立即生效。 */
    @Test void usesRealCurrentRoleAndOwnerInsteadOfClientIdentity() {
        var other = new ArtifactPrincipal("other", null, ConsumerType.USER, "other");
        assertThatThrownBy(() -> deletion.deleteAsset(other, new AssetDeleteRequest("a")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10003));
        sql.update("UPDATE users SET role_code='SYSTEM_ADMIN' WHERE user_id='other'");
        var result = deletion.deleteAsset(other, new AssetDeleteRequest("a"));
        assertThat(result.deleted()).isTrue();
        assertThat(sql.queryForObject("SELECT operator_id FROM audit_logs", String.class)).isEqualTo("other");
    }

    /** 已上架、草稿、下架资产均不能绕过先废弃流程。 */
    @Test void rejectsOtherLifecyclesAndInvalidIdentityBeforeMutation() {
        for (String state : List.of("published", "draft", "offline")) {
            sql.update("UPDATE market_assets SET lifecycle=? WHERE asset_id='a'", state);
            assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a")))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10005));
        }
        assertThatThrownBy(() -> deletion.deleteAsset(ArtifactPrincipal.anonymous(), new AssetDeleteRequest("a"))).isInstanceOf(BizException.class);
        sql.update("UPDATE users SET status='disabled' WHERE user_id='owner'");
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(BizException.class);
        assertThat(count("market_asset_versions")).isEqualTo(2); then(queue).shouldHaveNoInteractions();
    }

    /** 错误对象路径在任何版本删除或排队之前拒绝，避免孤立删除其他资产对象。 */
    @Test void validatesEveryObjectKeyBeforeAnyDeletion() {
        sql.update("UPDATE market_asset_versions SET file_path='pkg/other/1.1.0/package.zip' WHERE version_id='v2'");
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(BizException.class);
        assertThat(count("market_asset_versions")).isEqualTo(2); assertThat(count("market_asset_files")).isEqualTo(2);
        then(queue).shouldHaveNoInteractions();
    }

    /** 审核中、扫描中或Git同步中都要保留资产，不能只凭deprecated状态执行删除。 */
    @Test void rejectsBusyVersionsScansAndGitSync() {
        sql.update("UPDATE market_asset_versions SET moderation_status='PENDING',publish_result='pending' WHERE version_id='v2'");
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(BizException.class);
        sql.update("UPDATE market_asset_versions SET moderation_status='APPROVED',publish_result='success' WHERE version_id='v2'");
        sql.update("UPDATE market_asset_scans SET status='running'");
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(BizException.class);
        sql.update("UPDATE market_asset_scans SET status='done'");
        sql.update("INSERT INTO git_sources(git_source_id,user_id,name,repo_url,last_index_status,create_time,update_time) VALUES('git','owner','source','https://example.invalid/repo','syncing',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("UPDATE market_assets SET git_source_id='git',storage_mode='git'");
        assertThatThrownBy(() -> deletion.deleteAsset(owner, new AssetDeleteRequest("a"))).isInstanceOf(BizException.class);
        assertThat(count("market_asset_versions")).isEqualTo(2); assertThat(count("git_sources")).isEqualTo(1);
        then(queue).shouldHaveNoInteractions();
    }

    /** 等待资产锁期间状态改变，删除必须读到提交后的状态并拒绝，不能按请求前快照删除。 */
    @Test void rechecksLifecycleAfterWaitingForAssetLock() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try {
            var started = new CountDownLatch(1);
            var holder = new java.util.concurrent.atomic.AtomicReference<Future<?>>();
            new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(sql.getDataSource()))).executeWithoutResult(status -> {
                sql.queryForObject("SELECT asset_id FROM market_assets WHERE asset_id='a' FOR UPDATE", String.class);
                holder.set(executor.submit(() -> { started.countDown(); return deletion.deleteAsset(owner, new AssetDeleteRequest("a")); }));
                try { assertThat(started.await(2, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                sql.update("UPDATE market_assets SET lifecycle='published' WHERE asset_id='a'");
            });
            assertThatThrownBy(() -> holder.get().get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(BizException.class);
            assertThat(count("market_assets")).isEqualTo(1); assertThat(count("market_asset_versions")).isEqualTo(2);
            then(queue).shouldHaveNoInteractions();
        } finally { executor.shutdownNow(); }
    }

    /** 持有资产锁的并发事务先追加版本，整体删除取得锁后必须包含该新版本并一起提交。 */
    @Test void includesVersionsCommittedWhileWaitingForAssetLock() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try {
            var started = new CountDownLatch(1);
            var holder = new java.util.concurrent.atomic.AtomicReference<Future<com.openjiuwen.marketplace.lifecycle.AssetDeleteResponse>>();
            new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(sql.getDataSource()))).executeWithoutResult(status -> {
                sql.queryForObject("SELECT asset_id FROM market_assets WHERE asset_id='a' FOR UPDATE", String.class);
                holder.set(executor.submit(() -> { started.countDown(); return deletion.deleteAsset(owner, new AssetDeleteRequest("a")); }));
                try { assertThat(started.await(2, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                addVersion("v3", "1.2.0");
            });
            assertThat(holder.get().get(10, TimeUnit.SECONDS).deletedVersionCount()).isEqualTo(3);
            assertThat(count("market_asset_versions")).isZero(); then(queue).should(times(3)).enqueue(anyString(), any());
        } finally { executor.shutdownNow(); }
    }

    /** 索引入队失败发生在数据库提交后，保留已提交删除，由原有有界补偿和全量重建兜底。 */
    @Test void indexQueueFailureCannotUndoCommittedDatabaseDeletion() {
        willThrow(new IllegalStateException("redis unavailable")).given(redis).schedule(anyString(), anyString(), anyLong(), any());
        assertThat(deletion.deleteAsset(owner, new AssetDeleteRequest("a")).deleted()).isTrue();
        assertThat(count("market_assets")).isZero(); assertThat(count("audit_logs")).isEqualTo(1);
    }

    /** 同库其他资产的版本、文件和授权以及共享Git源全部保留，删除只按目标ID进行。 */
    @Test void keepsUnrelatedAssetsAndSharedGitSource() {
        sql.update("INSERT INTO market_assets(asset_id,asset_type,storage_mode,name,display_name,publisher_id,lifecycle,create_time,update_time) VALUES('b','skill','upload','other-package','其他资产','other','deprecated',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_asset_versions(version_id,asset_id,version,file_path,file_size,artifact_sha256,moderation_status,publish_result,create_time,update_time) VALUES('vb','b','1.0.0','pkg/b/1.0.0/package.zip',100,?,'APPROVED','success',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", "b".repeat(64));
        sql.update("INSERT INTO market_asset_files(file_id,version_id,path,create_time) VALUES('fb','vb','SKILL.md',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_group_skill_grants(grant_id,group_id,asset_id,created_by,create_time,update_time) VALUES('gb','g','b','other',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO git_sources(git_source_id,user_id,name,repo_url,last_index_status,create_time,update_time) VALUES('git','owner','source','https://example.invalid/repo','success',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("UPDATE market_assets SET git_source_id='git',storage_mode='git' WHERE asset_id='a'");
        deletion.deleteAsset(owner, new AssetDeleteRequest("a"));
        assertThat(sql.queryForList("SELECT asset_id FROM market_assets", String.class)).containsExactly("b");
        assertThat(sql.queryForList("SELECT version_id FROM market_asset_versions", String.class)).containsExactly("vb");
        assertThat(sql.queryForList("SELECT file_id FROM market_asset_files", String.class)).containsExactly("fb");
        assertThat(sql.queryForList("SELECT asset_id FROM market_group_skill_grants", String.class)).containsExactly("b");
        assertThat(count("git_sources")).isEqualTo(1);
    }

    @Configuration(proxyBeanMethods = false) @EnableTransactionManagement
    static class EventConfiguration { }
}
