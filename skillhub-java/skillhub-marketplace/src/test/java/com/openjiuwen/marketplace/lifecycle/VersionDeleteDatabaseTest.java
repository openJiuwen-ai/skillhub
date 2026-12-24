package com.openjiuwen.marketplace.lifecycle;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.openjiuwen.marketplace.mapper.*;
import com.openjiuwen.marketplace.service.impl.*;
import com.openjiuwen.marketplace.storage.ArtifactStorageService;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.mapper.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.publication.VersionDeletedEvent;
import com.openjiuwen.common.publication.DraftCleanupRequestedEvent;
import com.openjiuwen.common.redis.RedisClient;
import com.openjiuwen.common.search.AssetIndexChangedEvent;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import com.openjiuwen.common.storage.*;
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
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 真实DDL、MyBatis和Spring事务验证删除、最后版本确认、回滚及跨模块事件边界，只隔离Redis和S3传输。 */
class VersionDeleteDatabaseTest {
    private JdbcTemplate sql;
    private AnnotationConfigApplicationContext context;
    private VersionDeleteService deletion;
    private MarketAssetVersionsServiceImpl versions;
    private MarketAssetFilesServiceImpl files;
    private StorageDeletionQueue queue;
    private StorageService storage;
    private Probe probe;
    private SystemPermissionEvaluator permissions;
    private UsersService users;
    private final ArtifactPrincipal principal = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");

    /** 建立独立内存库，所有表级服务均连接实际Mapper，不接触开发环境。 */
    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource(); source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        sql = new JdbcTemplate(source);
        Path root = Path.of("").toAbsolutePath(); while (root != null && !Files.exists(root.resolve("db/init-ddl.sql"))) root = root.getParent();
        String ddl = Files.readString(Objects.requireNonNull(root).resolve("db/init-ddl.sql"));
        for (String table : List.of("market_assets", "market_asset_versions", "market_asset_files", "market_asset_scans", "market_review_records",
                "market_reviews", "market_feedbacks", "market_asset_likes", "market_asset_stars", "git_sources", "audit_logs", "market_group_skill_grants", "market_group_asset_approvals")) {
            var matcher = Pattern.compile("CREATE TABLE `" + table + "` \\(.*?\\) ENGINE=.*?;", Pattern.DOTALL).matcher(ddl);
            assertThat(matcher.find()).as(table).isTrue();
            // H2要求schema内索引名唯一，MySQL只要求表内唯一；仅为测试索引名加表前缀，保留生产字段和约束。
            sql.execute(matcher.group().replace("bigint unsigned", "bigint").replaceAll("KEY `([^`]+)`", "KEY `" + table + "_$1`"));
        }
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(new MybatisConfiguration());
        factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:/mapper/**/*.xml"));
        var sessions = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        var assets = bind(new MarketAssetsServiceImpl(), sessions.getMapper(MarketAssetsMapper.class));
        versions = bind(new MarketAssetVersionsServiceImpl(), sessions.getMapper(MarketAssetVersionsMapper.class));
        files = bind(new MarketAssetFilesServiceImpl(), sessions.getMapper(MarketAssetFilesMapper.class));
        queue = mock(StorageDeletionQueue.class); storage = mock(StorageService.class);
        given(queue.enqueue(anyString(), any())).willAnswer(call -> ((Instant)call.getArgument(1)).plus(StorageDeletionQueue.RETENTION));
        var artifacts = new ArtifactStorageService(storage, new StorageProperties(), versions, queue);
        probe = new Probe(sql); context = new AnnotationConfigApplicationContext(); context.register(EventsConfiguration.class);
        context.registerBean(Probe.class, () -> probe); context.refresh();
        permissions = mock(SystemPermissionEvaluator.class); users = mock(UsersService.class);
        given(users.getById("owner")).willReturn(Users.builder().userId("owner").roleCode("USER").status("active").build());
        deletion = new VersionDeleteService(assets, versions, files,
                bind(new MarketAssetScansServiceImpl(), sessions.getMapper(MarketAssetScansMapper.class)),
                bind(new MarketReviewRecordsServiceImpl(), sessions.getMapper(MarketReviewRecordsMapper.class)),
                bind(new MarketReviewsServiceImpl(), sessions.getMapper(MarketReviewsMapper.class)),
                bind(new MarketFeedbacksServiceImpl(), sessions.getMapper(MarketFeedbacksMapper.class)),
                bind(new MarketAssetLikesServiceImpl(), sessions.getMapper(MarketAssetLikesMapper.class)),
                bind(new MarketAssetStarsServiceImpl(), sessions.getMapper(MarketAssetStarsMapper.class)),
                bind(new GitSourcesServiceImpl(), sessions.getMapper(GitSourcesMapper.class)), artifacts,
                new DataSourceTransactionManager(source), context, permissions, users);
        sql.update("INSERT INTO market_assets (asset_id,asset_type,storage_mode,name,display_name,publisher_id,lifecycle,create_time,update_time) VALUES ('a','skill','upload','demo','测试资产','owner','published',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        insertVersion("v1", "1.0.0", 1); insertVersion("v2", "1.1.0", 2);
        sql.update("INSERT INTO market_asset_files (file_id,version_id,path,create_time) VALUES ('f1','v1','SKILL.md',CURRENT_TIMESTAMP),('f2','v2','SKILL.md',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_asset_scans (scan_id,asset_id,version_id,status,create_time) VALUES ('s','a','v2','done',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_review_records (review_record_id,asset_id,version_id,status,create_time,update_time) VALUES ('r','a','v2','approved',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_reviews (review_id,asset_id,user_id,score,create_time,update_time) VALUES ('rating','a','u',5,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_feedbacks (feedback_id,asset_id,user_id,create_time,update_time) VALUES ('feedback','a','u',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_asset_likes (like_id,asset_id,user_id,create_time) VALUES ('like','a','u',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_asset_stars (star_id,asset_id,user_id,create_time) VALUES ('star','a','u',CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_group_skill_grants (grant_id,group_id,asset_id,version_id,created_by,create_time,update_time) VALUES ('grant','g','a','v2','owner',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("INSERT INTO market_group_asset_approvals (approval_id,group_id,asset_id,version_id,applicant_id,create_time) VALUES ('approval','g','a','v2','owner',CURRENT_TIMESTAMP)");
    }

    /** 测试后关闭内存库，保留所有生产测试类。 */
    @AfterEach void close() { if (context != null) context.close(); if (sql != null) sql.execute("SHUTDOWN"); }
    /** 连接实际Mapper。 */
    private <S extends ServiceImpl<?,?>> S bind(S service, Object mapper) { ReflectionTestUtils.setField(service, "baseMapper", mapper); return service; }
    /** 固定创建时间，验证有效版本排序不受删除时间影响。 */
    private void insertVersion(String id, String version, int hour) {
        sql.update("INSERT INTO market_asset_versions (version_id,asset_id,version,file_path,artifact_sha256,moderation_status,publish_result,create_time,update_time) VALUES (?,'a',?,?,?,'APPROVED','success',?,?)",
                id,version,"pkg/a/" + version + "/package.zip","a".repeat(64),LocalDateTime.of(2026,1,1,hour,0),LocalDateTime.of(2026,1,1,hour,0));
    }
    /** 通过可信作者身份调用人工删除入口，后台清理仍使用独立内部入口。 */
    private VersionDeleteResponse delete(String version, boolean confirm) { return deletion.delete(principal, new VersionDeleteRequest(version, confirm)); }
    /** 统计指定测试表，不包含外部输入。 */
    private int count(String table) { return sql.queryForObject("SELECT count(*) FROM " + table, Integer.class); }

    /** 删除当前有效版本时回退，保留部分版本授权及资产级互动；对象仅排队。 */
    @Test void deletesCurrentVersionAndRecomputesEffectiveVersion() {
        var result = delete("v2", false);
        assertThat(result.assetDeleted()).isFalse(); assertThat(result.effectiveVersionId()).isEqualTo("v1");
        assertThat(versions.getById("v2")).isNull(); assertThat(count("market_asset_files")).isEqualTo(1);
        assertThat(count("market_asset_scans")).isZero(); assertThat(count("market_review_records")).isZero();
        for (String table : List.of("market_assets", "market_reviews", "market_feedbacks", "market_asset_likes", "market_asset_stars", "market_group_skill_grants", "market_group_asset_approvals", "audit_logs"))
            assertThat(count(table)).as(table).isEqualTo(1);
        assertThat(result.objectCleanupScheduled()).isTrue();
        assertThat(result.objectCleanupAfter()).isAfter(LocalDateTime.now(com.openjiuwen.common.constant.TimeConstants.ZONE).plusDays(6));
        then(queue).should().enqueue(eq("pkg/a/1.1.0/package.zip"), any()); then(storage).shouldHaveNoInteractions();
        assertThat(probe.indexes).containsExactly("a");
        assertThat(sql.queryForList("SELECT operator_id FROM audit_logs", String.class)).containsExactly("owner");
        assertThat(versions.findLatestAvailable(List.of(new AssetVersionScope("a",false,Set.of("v2"))))).isEmpty();
    }

    /** 管理员可删除他人版本及确认删除最后版本，审计始终记录管理员本人。 */
    @Test void administratorCanDeleteOtherAuthorsVersionsWithOwnAuditIdentity() {
        var admin = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("SYSTEM_ADMIN").status("active").build());
        var first = deletion.delete(admin, new VersionDeleteRequest("v2", false));
        assertThat(first.assetDeleted()).isFalse(); assertThat(first.effectiveVersionId()).isEqualTo("v1");
        var last = deletion.delete(admin, new VersionDeleteRequest("v1", true));
        assertThat(last.assetDeleted()).isTrue(); assertThat(count("market_assets")).isZero();
        assertThat(sql.queryForList("SELECT operator_id FROM audit_logs", String.class)).containsOnly("admin");
        then(queue).should(times(2)).enqueue(anyString(), any());
    }

    /** 普通用户和审核员无权删除他人版本；确认标记不赋予权限，也不泄露最后版本确认信息。 */
    @ParameterizedTest @CsvSource({"USER", "REVIEWER"})
    void nonAuthorCannotDeleteEvenWithConfirmation(String role) {
        var other = new ArtifactPrincipal("other", null, ConsumerType.USER, "other");
        given(users.getById("other")).willReturn(Users.builder().userId("other").roleCode(role).status("active").build());
        // 模拟最后版本，确保权限判断先于最后版本确认提示。
        sql.update("DELETE FROM market_asset_versions WHERE version_id='v1'");
        for (boolean confirm : new boolean[]{false, true}) {
            assertThatThrownBy(() -> deletion.delete(other, new VersionDeleteRequest("v2", confirm)))
                    .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        }
        assertThat(versions.getById("v2")).isNotNull(); assertThat(count("market_asset_files")).isEqualTo(2);
        assertThat(count("audit_logs")).isZero(); assertThat(probe.indexes).isEmpty(); then(queue).shouldHaveNoInteractions();
    }

    /** 管理员降级后重新读取用户角色，不能继续删除其他作者的最后版本。 */
    @Test void demotedAdministratorCannotDeleteRemainingVersion() {
        var admin = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("SYSTEM_ADMIN").status("active").build());
        deletion.delete(admin, new VersionDeleteRequest("v2", false));
        clearInvocations(queue);
        given(users.getById("admin")).willReturn(Users.builder().userId("admin").roleCode("USER").status("active").build());
        assertThatThrownBy(() -> deletion.delete(admin, new VersionDeleteRequest("v1", true)))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(versions.getById("v1")).isNotNull(); assertThat(count("audit_logs")).isEqualTo(1);
        assertThat(probe.indexes).hasSize(1); then(queue).shouldHaveNoInteractions();
    }

    /** 锁内发现作者已停用时，不能执行级联删除、清理登记或审计。 */
    @Test void disabledAuthorCannotDelete() {
        given(users.getById("owner")).willReturn(Users.builder().userId("owner").roleCode("USER").status("disabled").build());
        assertThatThrownBy(() -> delete("v2", false))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10002));
        assertThat(versions.getById("v2")).isNotNull(); assertThat(count("audit_logs")).isZero();
        assertThat(probe.indexes).isEmpty(); then(queue).shouldHaveNoInteractions();
    }

    /** 业务直调也必须登录；匿名或群组密钥均不能绕过HTTP入口执行人工删除。 */
    @Test void missingOrGroupIdentityCannotDelete() {
        for (var identity : Arrays.asList(null, ArtifactPrincipal.anonymous())) {
            assertThatThrownBy(() -> deletion.delete(identity, new VersionDeleteRequest("v2", true)))
                    .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10002));
        }
        var group = new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner");
        assertThatThrownBy(() -> deletion.delete(group, new VersionDeleteRequest("v2", true)))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(versions.getById("v2")).isNotNull(); assertThat(count("audit_logs")).isZero();
        then(permissions).shouldHaveNoInteractions(); then(queue).shouldHaveNoInteractions();
    }

    /** 即使是作者，缺少统一功能权限也不能触发删除。 */
    @Test void missingManagementPermissionPreventsDeletion() {
        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(principal, RolePermissions.ASSET_MANAGE_OWN);
        assertThatThrownBy(() -> delete("v2", false))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(versions.getById("v2")).isNotNull(); assertThat(count("audit_logs")).isZero();
        then(queue).shouldHaveNoInteractions(); then(users).shouldHaveNoInteractions();
    }

    /** 等待资产锁期间权限可能被撤回，锁内复核失败时不能执行任何删除副作用。 */
    @Test void revokedManagementPermissionIsRecheckedUnderLock() {
        willDoNothing().willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions)
                .require(principal, RolePermissions.ASSET_MANAGE_OWN);
        assertThatThrownBy(() -> delete("v2", false))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        assertThat(versions.getById("v2")).isNotNull(); assertThat(count("market_asset_files")).isEqualTo(2);
        assertThat(count("audit_logs")).isZero(); assertThat(probe.indexes).isEmpty(); then(queue).shouldHaveNoInteractions();
    }

    /** 删除非有效版本不影响当前版本；无剩余可用版本时仍保留资产。 */
    @Test void nonEffectiveAndNoEffectiveVersionAreHandled() {
        assertThat(delete("v1", false).effectiveVersionId()).isEqualTo("v2");
        insertVersion("v3", "1.2.0", 3); sql.update("UPDATE market_asset_versions SET publish_result='offline' WHERE version_id='v3'");
        var result = delete("v2", false); assertThat(result.effectiveVersionId()).isNull(); assertThat(result.assetDeleted()).isFalse();
        assertThat(count("market_assets")).isEqualTo(1);
    }

    /** 最后版本缺少明确确认时409，确认后清理资产级关系，历史审计保留。 */
    @Test void lastVersionRequiresConfirmationAndCascadesAssetRelations() {
        delete("v2", false);
        assertThatThrownBy(() -> delete("v1", false)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThat(versions.getById("v1")).isNotNull();
        var result = delete("v1", true); assertThat(result.assetDeleted()).isTrue(); assertThat(result.effectiveVersionId()).isNull();
        for (String table : List.of("market_assets", "market_asset_versions", "market_asset_files", "market_reviews", "market_feedbacks", "market_asset_likes", "market_asset_stars", "market_group_skill_grants", "market_group_asset_approvals"))
            assertThat(count(table)).as(table).isZero();
        assertThat(count("audit_logs")).isEqualTo(2); then(storage).shouldHaveNoInteractions();
    }

    /** 忙碌审核、扫描以及待审版本均不能删除，不遗留清理任务。 */
    @Test void activeReviewScanAndPendingVersionAreRejected() {
        sql.update("UPDATE market_asset_versions SET moderation_status='PENDING' WHERE version_id='v2'"); assertConflict();
        sql.update("UPDATE market_asset_versions SET moderation_status='APPROVED' WHERE version_id='v2'");
        sql.update("UPDATE market_asset_scans SET status='running' WHERE scan_id='s'"); assertConflict();
        sql.update("UPDATE market_asset_scans SET status='done' WHERE scan_id='s'");
        sql.update("UPDATE market_review_records SET status='pending' WHERE review_record_id='r'"); assertConflict();
        assertThat(versions.count()).isEqualTo(2); then(queue).shouldHaveNoInteractions();
    }
    /** 检查冲突的公共状态码。 */
    private void assertConflict() { assertThatThrownBy(() -> delete("v2", false)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005)); }

    /** 草稿和驳回版本可删除，删除后不可通过重复请求再次生成审计。 */
    @Test void draftAndRejectedVersionsCanBeDeletedAndRepeatedDeleteIs404() {
        sql.update("UPDATE market_asset_versions SET moderation_status='DRAFT',publish_result='pending' WHERE version_id='v1'");
        delete("v1", false);
        assertThatThrownBy(() -> delete("v1", false)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10004));
        sql.update("UPDATE market_asset_versions SET moderation_status='REJECTED',publish_result='failed' WHERE version_id='v2'");
        delete("v2", true); assertThat(count("audit_logs")).isEqualTo(2);
    }

    /** 登记队列失败时数据库版本、文件和关联记录全部回滚，不返回假删除成功。 */
    @Test void queueFailureRollsBackAllDatabaseChanges() {
        willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE)).given(queue).enqueue(anyString(), any());
        assertThatThrownBy(() -> delete("v2", false)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10009));
        assertThat(versions.count()).isEqualTo(2); assertThat(count("market_asset_files")).isEqualTo(2);
        assertThat(count("market_asset_scans")).isEqualTo(1); assertThat(count("market_review_records")).isEqualTo(1);
        assertThat(count("audit_logs")).isZero(); assertThat(probe.indexes).isEmpty();
    }

    /** 审计或资产关系监听失败时，最后版本及全部关联记录一起回滚，已有排队任务由回表保护。 */
    @Test void auditFailureRollsBackLastVersionAndRelations() {
        delete("v2", false); probe.fail = true;
        assertThatThrownBy(() -> delete("v1", true)).isInstanceOf(BizException.class);
        assertThat(count("market_assets")).isEqualTo(1); assertThat(versions.getById("v1")).isNotNull();
        assertThat(count("market_reviews")).isEqualTo(1); assertThat(count("market_group_skill_grants")).isEqualTo(1);
        assertThat(count("audit_logs")).isEqualTo(1); assertThat(probe.indexes).hasSize(1);
    }

    /** 关联表删除返回false但还有记录时，拒绝继续删除版本。 */
    @Test void childDeleteCannotSilentlyLeaveOrphans() {
        var failing = spy(files); willReturn(false).given(failing).remove(any()); ReflectionTestUtils.setField(deletion,"files",failing);
        assertThatThrownBy(() -> delete("v2",false)).isInstanceOf(BizException.class);
        assertThat(versions.count()).isEqualTo(2); assertThat(count("market_asset_files")).isEqualTo(2); then(queue).shouldHaveNoInteractions();
    }

    /** 新隔离路径按数据库原值登记，跨资产或非标准对象路径拒绝删除。 */
    @Test void usesActualIsolatedPathAndRejectsMismatchedPath() {
        String key = StorageWriteScope.allocate().packageFile("a","1.1.0").key();
        sql.update("UPDATE market_asset_versions SET file_path=? WHERE version_id='v2'",key);
        delete("v2",false); then(queue).should().enqueue(eq(key),any());
        sql.update("UPDATE market_asset_versions SET file_path='pkg/other/1.0.0/package.zip' WHERE version_id='v1'");
        assertThatThrownBy(() -> delete("v1",true)).isInstanceOfSatisfying(BizException.class,e -> assertThat(e.getCode()).isEqualTo(10006));
        assertThat(versions.getById("v1")).isNotNull();
    }

    /** 两次并发删除相同版本仅一个成功，另一个404，不重复审计。 */
    @Test void concurrentDeleteHasOneWinner() throws Exception {
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        Callable<Integer> action = () -> { start.await(); try { delete("v2",false); return 200; } catch (BizException e) { return e.getCode(); } };
        try { var a=pool.submit(action); var b=pool.submit(action); start.countDown();
            assertThat(List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,10004);
        } finally { pool.shutdownNow(); }
        assertThat(count("audit_logs")).isEqualTo(1); assertThat(versions.count()).isEqualTo(1);
    }

    /** 两个不同版本同时删除时，后获得资产锁的请求必须重新检查最后版本确认，不能把整份资产误删。 */
    @Test void concurrentDifferentDeletesStillRequireLastVersionConfirmation() throws Exception {
        var pool=Executors.newFixedThreadPool(2); var start=new CountDownLatch(1);
        try {
            var a=pool.submit(()->attempt("v1",start)); var b=pool.submit(()->attempt("v2",start)); start.countDown();
            assertThat(List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,10005);
        } finally {pool.shutdownNow();}
        assertThat(versions.count()).isEqualTo(1); assertThat(count("market_assets")).isEqualTo(1); assertThat(count("audit_logs")).isEqualTo(1);
    }

    /** 并发用例返回公共业务码而不吞掉未知错误。 */
    private int attempt(String version,CountDownLatch start) throws InterruptedException {
        start.await(); try {delete(version,false);return 200;} catch(BizException failure){return failure.getCode();}
    }

    /** 本轮固定截止时间保留至少30天，秒级精度明确覆盖临界值，不依赖等待时间。 */
    private LocalDateTime cutoff() {
        return LocalDateTime.now(com.openjiuwen.common.constant.TimeConstants.ZONE).minusDays(30).minusMinutes(1)
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }

    /** 准备未送审草稿，仍使用生产表字段，不修改已有正式版本。 */
    private void draft(String id, LocalDateTime updatedAt) {
        sql.update("UPDATE market_asset_versions SET moderation_status='DRAFT',publish_result='pending',review_record_id=NULL,update_time=? WHERE version_id=?", updatedAt, id);
    }

    /** 游标筛选只选严格过期且未送审的草稿，不误选PENDING、其他审核状态或刚满30天记录。 */
    @Test void expiredDraftCandidatesUseUpdateTimeAndStrictCutoff() {
        var cutoff = cutoff(); draft("v1", cutoff.minusSeconds(1)); draft("v2", cutoff.minusSeconds(1));
        sql.update("UPDATE market_asset_versions SET moderation_status='PENDING' WHERE version_id='v2'");
        for (int i = 3; i <= 7; i++) { insertVersion("v" + i, "1." + i + ".0", i); draft("v" + i, cutoff.minusDays(1)); }
        sql.update("UPDATE market_asset_versions SET update_time=? WHERE version_id='v3'", cutoff);
        sql.update("UPDATE market_asset_versions SET update_time=? WHERE version_id='v4'", cutoff.plusSeconds(1));
        sql.update("UPDATE market_asset_versions SET review_record_id='submitted' WHERE version_id='v5'");
        sql.update("UPDATE market_asset_versions SET moderation_status='APPROVED' WHERE version_id='v6'");
        sql.update("UPDATE market_asset_versions SET moderation_status='REJECTED' WHERE version_id='v7'");
        assertThat(versions.findExpiredDraftIds(null, cutoff, 1)).containsExactly("v1");
        assertThat(versions.findExpiredDraftIds("v1", cutoff, 100)).isEmpty();
        assertThatThrownBy(() -> versions.findExpiredDraftIds(null, cutoff, 101)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> versions.findExpiredDraftIds(null, cutoff, 0)).isInstanceOf(BizException.class);
        then(queue).shouldHaveNoInteractions();
    }

    /** 后台删除保留正式版本、资产级互动和授权，使用system审计且对象只登记七天延迟清理。 */
    @Test void expiredDraftDeletionReusesCascadeAndDelayedObjects() {
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1));
        assertThat(deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isTrue();
        assertThat(versions.getById("v1")).isNull(); assertThat(versions.getById("v2").getModerationStatus()).isEqualTo("APPROVED");
        for (String table : List.of("market_assets", "market_asset_files", "market_group_skill_grants", "market_group_asset_approvals", "market_reviews"))
            assertThat(count(table)).as(table).isEqualTo(1);
        assertThat(sql.queryForList("SELECT operation_type FROM audit_logs", String.class)).containsExactly("draft_cleanup");
        assertThat(sql.queryForList("SELECT source FROM audit_logs", String.class)).containsExactly("system");
        assertThat(sql.queryForList("SELECT operator_id FROM audit_logs", String.class)).containsExactly((String) null);
        then(permissions).shouldHaveNoInteractions(); then(users).shouldHaveNoInteractions();
        then(queue).should().enqueue(eq("pkg/a/1.0.0/package.zip"), any()); then(storage).shouldHaveNoInteractions();
        assertThat(deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isFalse();
        assertThat(count("audit_logs")).isEqualTo(1);
    }

    /** 只有最后版本属于纯草稿资产才允许自动清理主记录，授权审批仍由事务事件按模块清理。 */
    @Test void expiredLastDraftCanRemoveOnlyDraftAsset() {
        delete("v2", false);
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1));
        for (String lifecycle : List.of("published", "offline", "deprecated")) {
            sql.update("UPDATE market_assets SET lifecycle=? WHERE asset_id='a'", lifecycle);
            assertThat(deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isFalse();
            assertThat(versions.getById("v1")).isNotNull();
        }
        sql.update("UPDATE market_assets SET lifecycle='draft' WHERE asset_id='a'");
        assertThat(deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isTrue();
        for (String table : List.of("market_assets", "market_asset_versions", "market_asset_files", "market_group_skill_grants", "market_group_asset_approvals", "market_reviews"))
            assertThat(count(table)).as(table).isZero();
        assertThat(count("audit_logs")).isEqualTo(2);
    }

    /** 候选查询之后更新或送审的版本在锁内重新判断，不能使用扫描时的旧状态直接删除。 */
    @Test void expiredDraftRechecksChangedCandidateBeforeDeletion() {
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1));
        assertThat(versions.findExpiredDraftIds(null, cutoff, 100)).containsExactly("v1");
        sql.update("UPDATE market_asset_versions SET moderation_status='PENDING' WHERE version_id='v1'");
        assertThat(deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isFalse();
        draft("v1", cutoff.plusSeconds(1));
        assertThat(deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isFalse();
        draft("v1", cutoff.minusDays(1)); sql.update("UPDATE market_asset_versions SET review_record_id='r' WHERE version_id='v1'");
        assertThat(deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isFalse();
        // 即使主版本指针不完整，有实际审核记录也按已送审处理。
        draft("v2", cutoff.minusDays(1));
        assertThat(deletion.deleteExpiredDraft("v2", cutoff, () -> { })).isFalse();
        then(queue).shouldHaveNoInteractions(); assertThat(probe.indexes).isEmpty();
    }

    /** 排队和审计任一失败都回滚草稿、文件和记录，不访问真实对象存储。 */
    @Test void expiredDraftRollbackProtectsAllDatabaseRows() {
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1));
        willThrow(new BizException(CommonErrorCode.SERVICE_UNAVAILABLE)).given(queue).enqueue(anyString(), any());
        assertThatThrownBy(() -> deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isInstanceOf(BizException.class);
        assertThat(versions.getById("v1")).isNotNull(); assertThat(count("market_asset_files")).isEqualTo(2);
        willAnswer(call -> ((Instant)call.getArgument(1)).plus(StorageDeletionQueue.RETENTION)).given(queue).enqueue(anyString(), any());
        probe.fail = true;
        assertThatThrownBy(() -> deletion.deleteExpiredDraft("v1", cutoff, () -> { })).isInstanceOf(BizException.class);
        assertThat(versions.getById("v1")).isNotNull(); assertThat(count("audit_logs")).isZero();
        assertThat(probe.indexes).isEmpty(); then(storage).shouldHaveNoInteractions();
    }

    /** 持锁检查在提交前失败也必须回滚；已登记对象任务由执行时回表保护，不能在事务内删除对象。 */
    @Test void lostLeaseBeforeDraftCommitRollsBack() {
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1));
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        assertThatThrownBy(() -> deletion.deleteExpiredDraft("v1", cutoff, () -> {
            if (checks.incrementAndGet() == 2) throw new BizException(CommonErrorCode.CONFLICT);
        })).isInstanceOf(BizException.class);
        assertThat(versions.getById("v1")).isNotNull(); assertThat(count("market_asset_files")).isEqualTo(2);
        assertThat(count("audit_logs")).isZero(); assertThat(probe.indexes).isEmpty();
        then(storage).shouldHaveNoInteractions();
    }

    /** 分批删除真实数据时游标不漂移；一条路径异常及一条已送审草稿不影响后续正常候选。 */
    @Test void draftCleanupContinuesPastFailedAndSkippedCandidatesWithoutOffset() {
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1)); draft("v2", cutoff.minusDays(1));
        sql.update("UPDATE market_asset_versions SET file_path='pkg/other/1.0.0/package.zip' WHERE version_id='v1'");
        insertVersion("v3", "1.2.0", 3); draft("v3", cutoff.minusDays(1));
        var redis = mock(RedisClient.class); given(redis.renewIfValue(anyString(), anyString(), any())).willReturn(true);
        var listener = new DraftCleanupListener(versions, deletion, redis);
        listener.clean(new DraftCleanupRequestedEvent(cutoff, 1, "owner"));
        assertThat(versions.getById("v1")).isNotNull(); assertThat(versions.getById("v2")).isNotNull(); assertThat(versions.getById("v3")).isNull();
        assertThat(count("audit_logs")).isEqualTo(1); then(queue).should().enqueue(eq("pkg/a/1.2.0/package.zip"), any());
    }

    /** 并发任务仅一条删除成功，另一条读取新状态后跳过，不重复审计或清理登记。 */
    @Test void concurrentExpiredDraftCleanupHasOneWinner() throws Exception {
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1));
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        Callable<Boolean> action = () -> { start.await(); return deletion.deleteExpiredDraft("v1", cutoff, () -> { }); };
        try {
            var a = pool.submit(action); var b = pool.submit(action); start.countDown();
            assertThat(List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        } finally { pool.shutdownNow(); }
        assertThat(count("audit_logs")).isEqualTo(1); then(queue).should().enqueue(eq("pkg/a/1.0.0/package.zip"), any());
    }

    /** 用户持有资产锁送审时，任务虽然定位到旧草稿，也必须等锁后读取PENDING并跳过。 */
    @Test void draftSubmittedWhileCleanupWaitsForAssetLockIsPreserved() throws Exception {
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1));
        var located = new CountDownLatch(1); var reading = spy(versions);
        willAnswer(call -> { var found = call.callRealMethod(); located.countDown(); return found; }).given(reading).getById("v1");
        ReflectionTestUtils.setField(deletion, "versions", reading);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var userTransaction = new org.springframework.transaction.support.TransactionTemplate(
                    new DataSourceTransactionManager(Objects.requireNonNull(sql.getDataSource())));
            Future<Boolean> result = userTransaction.execute(status -> {
                sql.queryForList("SELECT asset_id FROM market_assets WHERE asset_id='a' FOR UPDATE");
                sql.update("UPDATE market_asset_versions SET moderation_status='PENDING',review_record_id='submitted' WHERE version_id='v1'");
                var pending = pool.submit(() -> deletion.deleteExpiredDraft("v1", cutoff, () -> { }));
                try { assertThat(located.await(10, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new AssertionError(ex); }
                return pending;
            });
            assertThat(Objects.requireNonNull(result).get(20, TimeUnit.SECONDS)).isFalse();
        } finally { pool.shutdownNow(); }
        assertThat(versions.getById("v1").getModerationStatus()).isEqualTo("PENDING");
        assertThat(count("market_asset_files")).isEqualTo(2); then(queue).shouldHaveNoInteractions();
    }

    /** DRAFT主状态也不能绕过正在执行的扫描保护；任务下一轮再判断，不删除关联扫描。 */
    @Test void draftWithRunningScanIsPreserved() {
        var cutoff = cutoff(); draft("v1", cutoff.minusDays(1));
        sql.update("INSERT INTO market_asset_scans (scan_id,asset_id,version_id,status,create_time) VALUES ('running','a','v1','running',CURRENT_TIMESTAMP)");
        assertThatThrownBy(() -> deletion.deleteExpiredDraft("v1", cutoff, () -> { }))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10005));
        assertThat(versions.getById("v1")).isNotNull(); assertThat(count("market_asset_scans")).isEqualTo(2);
        then(queue).shouldHaveNoInteractions();
    }

    /** 未超过30天的截止时间不能通过内部调用缩短保留期。 */
    @Test void draftCleanupCannotShortenRetention() {
        assertThatThrownBy(() -> deletion.deleteExpiredDraft("v1", LocalDateTime.now(), () -> { }))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
        then(queue).shouldHaveNoInteractions();
    }

    /** Git同步中版本不得被手动删除。 */
    @Test void syncingGitSourceRejectsDeletion() {
        sql.update("INSERT INTO git_sources (git_source_id,user_id,name,repo_url,last_index_status,create_time,update_time) VALUES ('git','owner','test','https://example.invalid/repo','syncing',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        sql.update("UPDATE market_assets SET git_source_id='git',storage_mode='git' WHERE asset_id='a'");
        assertConflict(); then(queue).shouldHaveNoInteractions();
    }

    @Configuration(proxyBeanMethods=false) @EnableTransactionManagement static class EventsConfiguration { }

    /** 事务监听替身隔离业务模块依赖，生产授权和审计监听器另有独立测试。 */
    static class Probe {
        private final JdbcTemplate sql;
        private boolean fail;
        private final List<String> indexes=new CopyOnWriteArrayList<>();
        Probe(JdbcTemplate sql) { this.sql=sql; }
        /** 模拟各表归属模块的事务写边界，失败发生在SQL之后以检验真实回滚。 */
        @TransactionalEventListener(phase=TransactionPhase.BEFORE_COMMIT)
        public void audit(VersionDeletedEvent event) {
            if(event.assetDeleted()) {
                sql.update("DELETE FROM market_group_skill_grants WHERE asset_id=?",event.assetId());
                sql.update("DELETE FROM market_group_asset_approvals WHERE asset_id=?",event.assetId());
            }
            sql.update("INSERT INTO audit_logs (audit_id,object_type,object_id,object_name,object_version,operation_type,operator_id,source,create_time) VALUES (?,'asset',?,?,?,?,?,?,CURRENT_TIMESTAMP)",
                    UUID.randomUUID().toString(),event.assetId(),event.displayName(),event.version(),event.draftCleanup() ? "draft_cleanup" : "version_delete",
                    event.operatorId(),event.draftCleanup() ? "system" : "api");
            if(fail) throw new BizException(CommonErrorCode.INTERNAL_ERROR);
        }
        /** 原事务成功提交后才执行索引通知。 */
        @TransactionalEventListener(phase=TransactionPhase.AFTER_COMMIT)
        public void index(AssetIndexChangedEvent event) { indexes.addAll(event.assetIds()); }
    }
}
