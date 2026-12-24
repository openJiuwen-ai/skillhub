package com.openjiuwen.marketplace.publication;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.marketplace.controller.AssetPackageController;
import com.openjiuwen.marketplace.mapper.*;
import com.openjiuwen.marketplace.entity.MarketAssetFiles;
import com.openjiuwen.marketplace.service.impl.*;
import com.openjiuwen.marketplace.storage.ArtifactStorageService;
import com.openjiuwen.marketplace.review.config.ReviewScanExecutorConfig;
import com.openjiuwen.marketplace.review.engine.BuiltInCodeScanner;
import com.openjiuwen.marketplace.review.engine.ScanNodeDispatcher;
import com.openjiuwen.marketplace.review.listener.PublicationReviewScanListener;
import com.openjiuwen.marketplace.review.service.ReviewWorkflowService;
import com.openjiuwen.marketplace.review.service.impl.ReviewWorkflowServiceImpl;
import com.openjiuwen.marketplace.review.support.ReviewHistorySnapshotWriter;
import com.openjiuwen.marketplace.review.support.ReviewOperationLockGuard;
import com.openjiuwen.marketplace.review.support.ReviewScanRecoveryTask;
import com.openjiuwen.marketplace.validation.*;
import com.openjiuwen.common.data.mapper.*;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.publication.AssetPublicationSubmittedEvent;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import com.openjiuwen.common.redis.DistributedLock;
import com.openjiuwen.common.redis.RedisKeyConstants;
import com.openjiuwen.common.storage.*;
import com.openjiuwen.common.trace.TraceTaskDecorator;
import com.openjiuwen.common.web.GlobalExceptionHandler;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.*;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 实际DDL、Mapper、ZIP管线及Spring事务集成测试，只在内存库注入模拟身份，不写环境配置或真实用户。 */
class PublicationDatabaseTest {
    private JdbcTemplate sql;
    private SqlSessionTemplate sessions;
    private DataSourceTransactionManager transactions;
    private MarketAssetsServiceImpl assets;
    private MarketAssetVersionsServiceImpl versions;
    private MarketAssetFilesServiceImpl files;
    private PackageInspectionEngine inspectionEngine;
    private AssetPublicationService publications;
    private AssetPublicationConflictChecker conflicts;
    private MemoryStorage storage;
    private ApplicationEventPublisher events;
    private SystemPermissionEvaluator permissions;
    private DistributedLock publicationLocks;
    private final ArtifactPrincipal principal = new ArtifactPrincipal("publisher", null, ConsumerType.USER, "publisher");
    private final ArtifactPrincipal otherPublisher = new ArtifactPrincipal("other", null, ConsumerType.USER, "other");

    /** 每条用例独立建库，隔离身份与存储传输，其余执行生产实现。 */
    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        sql = new JdbcTemplate(source);
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("db/init-ddl.sql"))) root = root.getParent();
        String ddl = Files.readString(Objects.requireNonNull(root).resolve("db/init-ddl.sql"));
        for (String table : List.of("market_assets", "market_asset_versions", "market_asset_files", "market_categories",
                "market_review_records", "market_asset_scans", "market_review_flows", "market_scan_endpoints")) {
            var match = Pattern.compile("CREATE TABLE `" + table + "` \\(.*?\\) ENGINE=.*?;", Pattern.DOTALL).matcher(ddl);
            assertThat(match.find()).as("生产DDL包含%s", table).isTrue(); sql.execute(match.group().replace("bigint unsigned", "bigint"));
        }
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(new MybatisConfiguration());
        factory.setMapperLocations(new PathMatchingResourcePatternResolver().getResources("classpath*:/mapper/**/*.xml"));
        sessions = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject())); transactions = new DataSourceTransactionManager(source);
        assets = bind(new MarketAssetsServiceImpl(), MarketAssetsMapper.class);
        versions = bind(new MarketAssetVersionsServiceImpl(), MarketAssetVersionsMapper.class);
        files = bind(new MarketAssetFilesServiceImpl(), MarketAssetFilesMapper.class);
        var categories = bind(new MarketCategoriesServiceImpl(), MarketCategoriesMapper.class);
        var flows = bind(new MarketReviewFlowsServiceImpl(), MarketReviewFlowsMapper.class);
        var endpoints = bind(new MarketScanEndpointsServiceImpl(), MarketScanEndpointsMapper.class);
        var reviews = bind(new MarketReviewRecordsServiceImpl(), MarketReviewRecordsMapper.class);
        var scans = bind(new MarketAssetScansServiceImpl(), MarketAssetScansMapper.class);
        permissions = mock(SystemPermissionEvaluator.class);
        var publisher = new PublicationPublisherProvider(permissions);
        storage = new MemoryStorage(); var artifacts = new ArtifactStorageService(storage, new StorageProperties(), versions, mock(StorageDeletionQueue.class));
        // 专家团外部引用有独立测试，本组只隔离引用读取，仍运行六类包规则。
        var rules = new AssetPackageRules((p,a,s) -> { });
        inspectionEngine = new PackageInspectionEngine(new PackageValidationProperties(), rules);
        var pipeline = new ValidationPipeline(inspectionEngine);
        var validation = new StagedPackageValidationService(storage, artifacts, pipeline); events = mock(ApplicationEventPublisher.class);
        publicationLocks = mock(DistributedLock.class);
        given(publicationLocks.tryLockAutoRenewal(anyString(), anyLong())).willReturn("publication-lock");
        conflicts = new AssetPublicationConflictChecker(assets, versions);
        publications = new AssetPublicationService(publisher, assets, versions, categories, files, artifacts, validation,
                new ReviewSubmissionService(flows, endpoints, reviews, scans), transactions, events, conflicts,
                new ReviewOperationLockGuard(publicationLocks, 60000));
    }

    /** 释放本用例全部内存数据。 */
    @AfterEach void close() { if (sql != null) sql.execute("SHUTDOWN"); }

    /** 注入实际Mapper，避免持久化边界被固定成功桩替代。 */
    private <S extends ServiceImpl<?,?>> S bind(S service, Class<?> mapper) {
        ReflectionTestUtils.setField(service, "baseMapper", sessions.getMapper(mapper)); return service;
    }
    /** 调用同一生产编排入口。 */
    private PublicationResponse publish(byte[] bytes, PublicationOptions options) {
        return publications.publish(principal, new ByteArrayInputStream(bytes), "package.zip", options);
    }

    /** 用实际资产记录验证预校验全局查重、目标资产归属、包身份和版本约束。 */
    @Test void previewChecksIdentifierAndVersionWithoutReservingOrWriting() throws Exception {
        var resolver = mock(ArtifactPrincipalResolver.class);
        given(resolver.resolve("Bearer owner")).willReturn(principal);
        given(resolver.resolve("Bearer other")).willReturn(otherPublisher);
        var controller = new AssetPackageController(resolver, new ValidationPipeline(inspectionEngine), conflicts);
        var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        byte[] bytes = PackageTestData.sample("agent-plugin-jira");

        mvc.perform(preview(bytes, "owner")).andExpect(status().isOk());
        var draft = draft(bytes, draftOptions());
        mvc.perform(preview(bytes, "owner")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(10005)).andExpect(jsonPath("$.data").isEmpty());
        byte[] nextVersion = nextPluginVersion(draft.version());
        mvc.perform(preview(nextVersion, "other")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(10005)).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(preview(bytes, "other").param("assetId", draft.assetId())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10004));
        mvc.perform(preview(bytes, "owner").param("assetId", "missing")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(10004));

        // 模拟原资产已上架，追加包沿用标识，只需要一个尚未占用的版本号。
        sql.update("UPDATE market_assets SET lifecycle='published' WHERE asset_id=?", draft.assetId());
        mvc.perform(preview(bytes, "owner").param("assetId", draft.assetId())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(10010));
        mvc.perform(preview(nextVersion, "owner").param("assetId", draft.assetId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value("9.8.7"));
        mvc.perform(preview(bytes, "owner").param("assetId", draft.assetId()).param("expectedName", "fake-name"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(10001));
        mvc.perform(preview(PackageTestData.sample("skill-sql-reviewer"), "owner").param("assetId", draft.assetId()))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value(10014));

        sql.update("UPDATE market_assets SET lifecycle='deprecated' WHERE asset_id=?", draft.assetId());
        mvc.perform(preview(bytes, "owner")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(10005));
        assertThat(assets.count()).isEqualTo(1);
        assertThat(versions.count()).isEqualTo(1);
        assertThat(storage.objects).hasSize(1);
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
    }

    /** 通过与页面相同的 ZIP 表单和登录头调用预校验。 */
    private MockMultipartHttpServletRequestBuilder preview(byte[] bytes, String token) {
        var request = multipart("/assets/validate")
                .file(new MockMultipartFile("file", "package.zip", "application/zip", bytes));
        request.header("Authorization", "Bearer " + token);
        return request;
    }

    /** 跨账号分别发布和保存草稿时，即使版本号不同，也竞争同一资产标识写锁。 */
    @Test void concurrentFirstPublishAndDraftUseOneGlobalIdentifierThroughCommit() throws Exception {
        byte[] bytes = PackageTestData.sample("agent-plugin-jira");
        String name;
        String version;
        try (var pack = inspectionEngine.validate(new ByteArrayInputStream(bytes), "package.zip", PackageValidationContext.empty())) {
            name = pack.result().name();
            version = pack.result().version();
        }
        byte[] nextVersion = nextPluginVersion(version);
        String key = RedisKeyConstants.LOCK_ASSET_IDENTIFIER_PREFIX + name;
        var locked = new CountDownLatch(1);
        var competed = new CountDownLatch(1);
        var acquired = new AtomicBoolean();
        var rowVisibleAtUnlock = new AtomicBoolean();
        given(publicationLocks.tryLockAutoRenewal(eq(key), anyLong())).willAnswer(call -> {
            if (!acquired.compareAndSet(false, true)) {
                competed.countDown();
                return null;
            }
            locked.countDown();
            assertThat(competed.await(10, TimeUnit.SECONDS)).isTrue();
            return "identifier-owner";
        });
        given(publicationLocks.unlockAutoRenewal(key, "identifier-owner")).willAnswer(call -> {
            // 另开物理连接验证释放锁时其他请求已能看到提交结果。
            try (var connection = Objects.requireNonNull(sql.getDataSource()).getConnection();
                 var query = connection.prepareStatement("SELECT COUNT(*) FROM market_assets WHERE name=?")) {
                query.setString(1, name);
                try (var rows = query.executeQuery()) {
                    rowVisibleAtUnlock.set(rows.next() && rows.getLong(1) == 1);
                }
            }
            return true;
        });
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> publish(bytes, new PublicationOptions()));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> assertThatThrownBy(() ->
                    publications.saveDraft(otherPublisher, new ByteArrayInputStream(nextVersion), "package.zip", draftOptions()))
                    .isInstanceOfSatisfying(BizException.class, ex -> {
                        assertThat(ex.getCode()).isEqualTo(10005);
                        assertThat(ex.getMessage()).contains("资产标识正在处理中");
                    }));
            second.get(20, TimeUnit.SECONDS);
            assertThat(first.get(20, TimeUnit.SECONDS).name()).isEqualTo(name);
        } finally {
            pool.shutdownNow();
        }
        assertThat(rowVisibleAtUnlock).isTrue();
        then(publicationLocks).should(times(2)).tryLockAutoRenewal(eq(key), anyLong());
        assertThat(assets.count()).isEqualTo(1);
        assertThat(versions.count()).isEqualTo(1);
        assertThat(storage.objects.keySet()).singleElement().asString().startsWith("pkg/");
    }

    /** 其他账号首次发布或保存草稿都无法抢占已送审的标识，原发布者仍可追加版本。 */
    @Test void submittedNameBlocksOtherPublishersRegardlessOfZipVersion() throws Exception {
        var submitted = publish(PackageTestData.sample("agent-plugin-jira"), new PublicationOptions());
        var nextVersion = nextPluginVersion(submitted.version());
        assertThatThrownBy(() -> publications.publish(otherPublisher, new ByteArrayInputStream(nextVersion),
                "package.zip", new PublicationOptions()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10005));
        assertThatThrownBy(() -> publications.saveDraft(otherPublisher, new ByteArrayInputStream(nextVersion),
                "package.zip", draftOptions()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10005));
        assertThat(storage.objects).hasSize(1);
        sql.update("UPDATE market_assets SET lifecycle='published' WHERE asset_id=?", submitted.assetId());
        var options = new PublicationOptions();
        options.setAssetId(submitted.assetId());
        assertThat(publish(nextVersion, options).assetId()).isEqualTo(submitted.assetId());
        assertThat(assets.count()).isEqualTo(1);
        assertThat(versions.count()).isEqualTo(2);
    }

    /** 历史上已存在跨账号同名资产时，草稿送审保持原记录并拒绝新增审核。 */
    @Test void historicalDuplicateDraftCannotEnterReview() throws Exception {
        var draft = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions());
        sql.update("""
                INSERT INTO market_assets (asset_id, asset_type, name, display_name, publisher_id, create_time, update_time)
                SELECT 'legacy-other-asset', asset_type, name, display_name, 'other', create_time, update_time
                FROM market_assets WHERE asset_id=?
                """, draft.assetId());
        assertThatThrownBy(() -> publications.submitDraft(principal, submission(draft)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10005));
        assertThat(versions.getById(draft.versionId()).getModerationStatus()).isEqualTo("DRAFT");
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
        assertThat(assets.count()).isEqualTo(2);
        assertThat(storage.objects).hasSize(1);
    }

    /** 草稿测试显式提供必填标签，不依赖ZIP标签作为缺参兜底。 */
    private DraftSaveOptions draftOptions() {
        var options = new DraftSaveOptions(); options.setTags(List.of("草稿标签")); return options;
    }

    /** 草稿复用实际生产入口，只有身份与存储传输使用内存替身。 */
    private DraftResponse draft(byte[] bytes, DraftSaveOptions options) {
        return publications.saveDraft(principal, new ByteArrayInputStream(bytes), "package.zip", options);
    }

    /** 从真实草稿响应建立送审参数，不接受前端指定发布者、审核状态或对象路径。 */
    private PublicationOptions submission(DraftResponse draft) {
        var options = new PublicationOptions(); options.setAssetId(draft.assetId()); options.setVersionId(draft.versionId()); return options;
    }

    /** 读取用户原始附件夹具，不转换目录、不运行脚本，也不改变文件名之外的版本声明。 */
    private byte[] flatSkillSample() throws Exception {
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/packages/text-stats_1.0.1.zip"))) {
            return input.readAllBytes();
        }
    }

    /** 平铺附件原字节存储，文件清单按ZIP根路径落库，真实发布者取登录主体而非包内author。 */
    @Test void publishesOriginalFlatSkillWithoutRepacking() throws Exception {
        byte[] bytes = flatSkillSample(); var result = publish(bytes, new PublicationOptions());
        assertThat(result.name()).isEqualTo("text-stats"); assertThat(result.version()).isEqualTo("1.0.0");
        var version = versions.getById(result.versionId());
        assertThat(storage.objects.get(version.getFilePath()).bytes()).isEqualTo(bytes);
        assertThat(files.findByVersion(result.versionId())).extracting(MarketAssetFiles::getPath)
                .containsExactly("SKILL.md", "plugin.yaml", "scripts/run.py");
        assertThat(assets.getById(result.assetId()).getPublisherId()).isEqualTo(principal.userId());
        assertThat(result.moderationStatus()).isEqualTo(ModerationStatus.PENDING);
    }

    /** 平铺Skill草稿仍使用表单标签，送审复用原包和文件，并在提交后派发一次扫描。 */
    @Test void savesAndSubmitsOriginalFlatSkillDraft() throws Exception {
        var first = draft(flatSkillSample(), draftOptions()); var objects = Map.copyOf(storage.objects);
        assertThat(assets.getById(first.assetId()).getTags()).isEqualTo("草稿标签");
        var workflow = mock(ReviewWorkflowService.class);
        try (var context = scanEvents(workflow)) {
            var result = publications.submitDraft(principal, submission(first));
            assertThat(result.versionId()).isEqualTo(first.versionId()); assertThat(result.fileCount()).isEqualTo(3);
            assertThat(storage.objects).isEqualTo(objects);
            then(workflow).should().dispatchPendingScan(result.reviewRecordId());
        }
    }

    /** 旧Skill上传不得落库或保留暂存对象，新接口不提供旧包自动转换。 */
    @Test void rejectsLegacySkillBeforePublicationAndCleansStaging() throws Exception {
        byte[] legacy = PackageTestData.legacySample("skill-sql-reviewer");
        assertThatThrownBy(() -> publish(legacy, new PublicationOptions())).isInstanceOf(PackageValidationException.class);
        assertThat(assets.count()).isZero(); assertThat(versions.count()).isZero(); assertThat(files.count()).isZero();
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
        assertThat(storage.objects).isEmpty();
    }

    /** 已保存的旧式Skill清单也不能送审，状态和原对象整体保留，不产生审核记录。 */
    @Test void refusesLegacySkillFileLayoutWhenSubmittingStoredDraft() throws Exception {
        var first = draft(flatSkillSample(), draftOptions()); var objects = Map.copyOf(storage.objects);
        sql.update("UPDATE market_asset_files SET path='text-stats/SKILL.md' WHERE version_id=? AND path='SKILL.md'", first.versionId());
        assertThatThrownBy(() -> publications.submitDraft(principal, submission(first))).isInstanceOf(PackageValidationException.class);
        assertThat(versions.getById(first.versionId()).getModerationStatus()).isEqualTo("DRAFT");
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans", Integer.class)).isZero();
        assertThat(storage.objects).isEqualTo(objects);
    }

    /** 草稿送审只推进原版本，原标签/文件/对象及ID保持不变，提交后只派发一次已有审核。 */
    @Test void submitsOriginalDraftAndDispatchesOnlyAfterCommitWithoutReuploading() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions());
        var before = versions.getById(first.versionId()); var objects = Map.copyOf(storage.objects);
        var fileIds = files.findByVersion(first.versionId()).stream().map(f -> f.getFileId()).toList();
        var workflow = mock(ReviewWorkflowService.class);
        willAnswer(call -> {
            assertThat(versions.getById(first.versionId()).getModerationStatus()).isEqualTo("PENDING");
            assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isEqualTo(1);
            return null;
        }).given(workflow).dispatchPendingScan(anyString());
        try (var context = scanEvents(workflow)) {
            var result = publications.submitDraft(principal, submission(first));
            assertThat(result.assetId()).isEqualTo(first.assetId()); assertThat(result.versionId()).isEqualTo(first.versionId());
            assertThat(result.fileCount()).isEqualTo(first.fileCount()); assertThat(result.size()).isEqualTo(first.size());
            assertThat(result.sha256()).isEqualTo(first.sha256());
            assertThat(assets.getById(first.assetId()).getLifecycle()).isEqualTo("draft");
            assertThat(assets.getById(first.assetId()).getTags()).isEqualTo("草稿标签");
            var version = versions.getById(first.versionId());
            assertThat(version.getModerationStatus()).isEqualTo("PENDING"); assertThat(version.getPublishResult()).isEqualTo("pending");
            assertThat(version.getReviewRecordId()).isEqualTo(result.reviewRecordId());
            assertThat(version.getFilePath()).isEqualTo(before.getFilePath()); assertThat(versions.count()).isEqualTo(1);
            assertThat(storage.objects).isEqualTo(objects);
            assertThat(files.findByVersion(first.versionId())).extracting(f -> f.getFileId()).containsExactlyElementsOf(fileIds);
            then(workflow).should(times(1)).dispatchPendingScan(result.reviewRecordId());
        }
    }

    /** 任一送审写入失败时恢复原草稿，不能留下审核/扫描记录，也不能清理已保存的对象。 */
    @Test void storedDraftSubmissionRollsBackAllRecordsAndNeverDeletesOriginalObjects() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions()); var objects = Map.copyOf(storage.objects);
        var workflow = mock(ReviewWorkflowService.class);
        var failingVersions = spy(versions);
        willReturn(false).given(failingVersions).update(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
        ReflectionTestUtils.setField(publications, "versions", failingVersions);
        try (var context = scanEvents(workflow)) {
            assertThatThrownBy(() -> publications.submitDraft(principal, submission(first))).isInstanceOf(BizException.class);
            assertThat(versions.getById(first.versionId()).getModerationStatus()).isEqualTo("DRAFT");
            assertThat(versions.getById(first.versionId()).getReviewRecordId()).isNull();
            assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
            assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans", Integer.class)).isZero();
            assertThat(storage.objects).isEqualTo(objects); then(workflow).shouldHaveNoInteractions();
        }
    }

    /** 事件已登记但事务随后失败时不派发扫描，草稿状态和原对象仍完整保留。 */
    @Test void rolledBackDraftSubmissionDoesNotDispatchRegisteredEvent() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions()); var objects = Map.copyOf(storage.objects);
        var workflow = mock(ReviewWorkflowService.class);
        try (var context = scanEvents(workflow)) {
            ApplicationEventPublisher failingEvents = event -> {
                context.publishEvent(event);
                if (event instanceof com.openjiuwen.common.search.AssetIndexChangedEvent) throw new IllegalStateException("模拟送审事务失败");
            };
            ReflectionTestUtils.setField(publications, "events", failingEvents);
            assertThatThrownBy(() -> publications.submitDraft(principal, submission(first))).isInstanceOf(IllegalStateException.class);
            assertThat(versions.getById(first.versionId()).getModerationStatus()).isEqualTo("DRAFT");
            assertThat(versions.getById(first.versionId()).getReviewRecordId()).isNull();
            assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
            assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans", Integer.class)).isZero();
            assertThat(storage.objects).isEqualTo(objects); then(workflow).shouldHaveNoInteractions();
        }
    }

    /** 存储检查后、取得行锁前版本指纹发生变化时拒绝送审，不能把校验过的旧对象套用到新记录。 */
    @Test void rechecksStoredDraftFingerprintUnderLockBeforeSubmission() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions()); var objects = Map.copyOf(storage.objects);
        var changingVersions = spy(versions);
        willAnswer(call -> {
            sql.update("UPDATE market_asset_versions SET file_size=file_size+1 WHERE version_id=?", first.versionId());
            return call.callRealMethod();
        }).given(changingVersions).findForUpdate(first.versionId());
        ReflectionTestUtils.setField(publications, "versions", changingVersions);
        assertThatThrownBy(() -> publications.submitDraft(principal, submission(first)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10005));
        assertThat(versions.getById(first.versionId()).getModerationStatus()).isEqualTo("DRAFT");
        assertThat(versions.getById(first.versionId()).getFileSize()).isEqualTo(first.size());
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
        assertThat(storage.objects).isEqualTo(objects);
    }

    /** 已提交资产不能继续保存或再次送审，旧草稿也不会重新出现在草稿列表。 */
    @Test void submittedAssetCannotSaveOrSubmitAnotherDraft() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions());
        var options = draftOptions(); options.setAssetId(first.assetId());
        var older = draft(nextPluginVersion(first.version()), options);
        publications.submitDraft(principal, submission(older));
        for (var candidate : List.of(first, older)) {
            assertThatThrownBy(() -> publications.submitDraft(principal, submission(candidate)))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10005));
        }
        assertThatThrownBy(() -> draft(new byte[]{1}, options)).isInstanceOf(BizException.class);
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans", Integer.class)).isEqualTo(1);
        assertThat(versions.count()).isEqualTo(2); assertThat(storage.objects).hasSize(2);
    }

    /** 同一草稿并发送审只有一条审核与内置扫描，原版本不会被复制或覆盖。 */
    @Test void concurrentDraftSubmissionsRegisterOneReview() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions()); var options = submission(first);
        var start = new CountDownLatch(1); var pool = Executors.newFixedThreadPool(2);
        Callable<Integer> attempt = () -> { start.await(); try { publications.submitDraft(principal, options); return 200; }
            catch (BizException conflict) { return conflict.getCode(); } };
        try {
            var one = pool.submit(attempt); var two = pool.submit(attempt); start.countDown();
            assertThat(List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 10005);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans", Integer.class)).isEqualTo(1);
            assertThat(versions.count()).isEqualTo(1); assertThat(storage.objects).hasSize(1);
        } finally { pool.shutdownNow(); }
    }

    /** 可信身份、归属、参数、存储与审核锁校验失败均不能推进草稿或创建审核记录。 */
    @Test void storedDraftSubmissionRejectsInvalidIdentityScopeAndDependencies() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions());
        assertThatThrownBy(() -> publications.submitDraft(null, submission(first))).isInstanceOf(BizException.class);
        var other = new ArtifactPrincipal("other", null, ConsumerType.USER, "other");
        assertThatThrownBy(() -> publications.submitDraft(other, submission(first)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10004));
        var options = submission(first); options.setAssetId(null);
        assertThatThrownBy(() -> publications.submitDraft(principal, options))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10001));
        options.setAssetId(first.assetId()); options.setVersionId("absent");
        assertThatThrownBy(() -> publications.submitDraft(principal, options))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10004));
        options.setVersionId(first.versionId()); options.setFlowId("absent-flow");
        assertThatThrownBy(() -> publications.submitDraft(principal, options)).isInstanceOf(BizException.class);
        options.setFlowId(null);
        given(publicationLocks.tryLockAutoRenewal(anyString(), anyLong())).willReturn(null);
        assertThatThrownBy(() -> publications.submitDraft(principal, options)).isInstanceOf(BizException.class);
        given(publicationLocks.tryLockAutoRenewal(anyString(), anyLong())).willReturn("publication-lock");
        var version = versions.getById(first.versionId()); var entry = storage.objects.get(version.getFilePath());
        storage.objects.put(version.getFilePath(), new MemoryStorage.Entry(new byte[]{1}, entry.type(), entry.attributes()));
        assertThatThrownBy(() -> publications.submitDraft(principal, options))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10006));
        assertThat(versions.getById(first.versionId()).getModerationStatus()).isEqualTo("DRAFT");
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
    }

    /** 生产审核执行器连接同一套实际Mapper，仅隔离Redis锁、外部扫描和未使用的人工审核历史边界。 */
    private ReviewWorkflowService scanWorkflow(ThreadPoolTaskExecutor executor, BuiltInCodeScanner scanner, DistributedLock locks) {
        return new ReviewWorkflowServiceImpl(assets, versions,
                bind(new MarketReviewRecordsServiceImpl(), MarketReviewRecordsMapper.class),
                bind(new MarketReviewFlowsServiceImpl(), MarketReviewFlowsMapper.class),
                bind(new MarketScanEndpointsServiceImpl(), MarketScanEndpointsMapper.class),
                bind(new MarketAssetScansServiceImpl(), MarketAssetScansMapper.class),
                mock(ScanNodeDispatcher.class), scanner, mock(ReviewHistorySnapshotWriter.class), executor,
                locks, new ReviewOperationLockGuard(locks, 60000), 60000, transactions,
                mock(ApplicationEventPublisher.class));
    }

    /** 将真实上传事件交给生产提交后监听器，其他模块的事件不在本模块测试中跨域写入。 */
    private AnnotationConfigApplicationContext scanEvents(ReviewWorkflowService workflow) {
        var context = new AnnotationConfigApplicationContext(); context.register(ScanEventsConfiguration.class);
        context.registerBean(ReviewWorkflowService.class, () -> workflow);
        context.registerBean(PublicationReviewScanListener.class); context.refresh();
        ReflectionTestUtils.setField(publications, "events", context);
        return context;
    }

    /** 上传返回时扫描仍在后台，重复事件不会新建审核或重复扫描，成功后进入人工待审核。 */
    @Test void committedPublicationDispatchesExistingReviewAsynchronouslyWithoutDuplicateRecords() throws Exception {
        var executor = new ReviewScanExecutorConfig().reviewScanExecutor(new TraceTaskDecorator(), 1, 1, 10);
        executor.initialize(); // 测试直接调用Bean工厂，显式补齐Spring容器的初始化阶段。
        var locks = mock(DistributedLock.class);
        given(locks.tryLockAutoRenewal(anyString(), anyLong())).willReturn("scan-owner");
        var scanner = spy(new BuiltInCodeScanner(files, versions, assets, inspectionEngine, storage));
        var entered = new CountDownLatch(1); var proceed = new CountDownLatch(1);
        long requestThread = Thread.currentThread().getId();
        willAnswer(call -> {
            assertThat(Thread.currentThread().getId()).isNotEqualTo(requestThread);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isEqualTo(1);
            entered.countDown(); assertThat(proceed.await(10, TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        }).given(scanner).scan(any());
        var workflow = scanWorkflow(executor, scanner, locks);
        try (var context = scanEvents(workflow)) {
            var result = publish(PackageTestData.sample("skill-sql-reviewer"), new PublicationOptions());
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(sql.queryForObject("SELECT status FROM market_review_records WHERE review_record_id=?", String.class, result.reviewRecordId()))
                    .isEqualTo("scanning");
            new TransactionTemplate(transactions).executeWithoutResult(status -> context.publishEvent(
                    new AssetPublicationSubmittedEvent(result.assetId(), result.versionId(), result.reviewRecordId(),
                            "publisher", "skill-sql-reviewer", "SQL审核", "1.0.0")));
            proceed.countDown(); executor.submit(() -> { }).get(10, TimeUnit.SECONDS);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans WHERE run_id=?", Integer.class, result.reviewRecordId())).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT status FROM market_review_records WHERE review_record_id=?", String.class, result.reviewRecordId()))
                    .isEqualTo("pending");
            assertThat(sql.queryForObject("SELECT status FROM market_asset_scans WHERE run_id=?", String.class, result.reviewRecordId())).isEqualTo("done");
            assertThat(versions.getById(result.versionId()).getReviewRecordId()).isEqualTo(result.reviewRecordId());
            assertThat(versions.getById(result.versionId()).getPublishResult()).isEqualTo("pending");
            then(scanner).should(times(1)).scan(any());
        } finally { proceed.countDown(); executor.shutdown(); }
    }

    /** 线程池拒绝首次派发时上传仍成功，原补偿任务可重投同一审核ID并完成扫描。 */
    @Test void rejectedScanDispatchIsRecoveredWithoutRegisteringAnotherReview() throws Exception {
        var worker = new ReviewScanExecutorConfig().reviewScanExecutor(new TraceTaskDecorator(), 1, 1, 10);
        worker.initialize(); // 生产线程池由Spring初始化，独立数据库测试在此完成同样的生命周期。
        var rejecting = mock(ThreadPoolTaskExecutor.class);
        willThrow(new TaskRejectedException("pool full")).willAnswer(call -> {
            worker.execute(call.getArgument(0)); return null;
        }).given(rejecting).execute(any(Runnable.class));
        var locks = mock(DistributedLock.class);
        given(locks.tryLockAutoRenewal(anyString(), anyLong())).willReturn("scan-owner");
        var workflow = scanWorkflow(rejecting, new BuiltInCodeScanner(files, versions, assets, inspectionEngine, storage), locks);
        try (var context = scanEvents(workflow)) {
            var result = publish(PackageTestData.sample("skill-sql-reviewer"), new PublicationOptions());
            assertThat(sql.queryForObject("SELECT status FROM market_asset_scans WHERE run_id=?", String.class, result.reviewRecordId())).isEqualTo("pending");
            var recovery = new ReviewScanRecoveryTask(
                    bind(new MarketReviewRecordsServiceImpl(), MarketReviewRecordsMapper.class),
                    bind(new MarketAssetScansServiceImpl(), MarketAssetScansMapper.class),
                    bind(new MarketReviewFlowsServiceImpl(), MarketReviewFlowsMapper.class), workflow, locks, 900000, 60000);
            recovery.recover(); worker.submit(() -> { }).get(10, TimeUnit.SECONDS);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans", Integer.class)).isEqualTo(1);
            assertThat(sql.queryForObject("SELECT status FROM market_review_records WHERE review_record_id=?", String.class, result.reviewRecordId())).isEqualTo("pending");
            assertThat(sql.queryForObject("SELECT status FROM market_asset_scans WHERE run_id=?", String.class, result.reviewRecordId())).isEqualTo("done");
        } finally { worker.shutdown(); }
    }

    @Configuration(proxyBeanMethods = false) @EnableTransactionManagement static class ScanEventsConfiguration { }

    /** 六类草稿均落真实表和指纹，但不触碰审核能力、不生成事件或对外有效版本。 */
    @Test void allSixDraftsHaveExactFingerprintsWithoutReviewOrIndexEvents() throws Exception {
        var noReview = mock(ReviewSubmissionService.class);
        ReflectionTestUtils.setField(publications, "review", noReview);
        for (String sample : List.of("skill-sql-reviewer", "swarmskill-sales-team", "agent-plugin-jira", "agent-mcp-weather", "agent-template-reviewer", "agent-group-data-quality")) {
            byte[] bytes = PackageTestData.sample(sample);
            var result = draft(bytes, draftOptions()); var version = versions.getById(result.versionId());
            assertThat(assets.getById(result.assetId()).getLifecycle()).isEqualTo("draft");
            assertThat(version.getModerationStatus()).isEqualTo("DRAFT"); assertThat(version.getPublishResult()).isEqualTo("pending");
            assertThat(version.getReviewRecordId()).isNull(); assertThat(version.getCreatedBy()).isEqualTo("publisher");
            assertThat(version.getArtifactSha256()).isEqualTo(HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
            assertThat(result.size()).isEqualTo(bytes.length); assertThat(storage.objects.get(version.getFilePath()).bytes()).isEqualTo(bytes);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_files WHERE version_id=?", Integer.class, result.versionId())).isEqualTo(result.fileCount());
            for (var file : files.list().stream().filter(f -> result.versionId().equals(f.getVersionId())).toList()) {
                byte[] content = PackageTestData.entries(sample).get((sample.equals("skill-sql-reviewer") ? "" : sample + "/") + file.getPath());
                assertThat(content).as(file.getPath()).isNotNull();
                assertThat(Long.parseLong(file.getFileSize())).isEqualTo(content.length);
                assertThat(file.getFileSha256()).isEqualTo(HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content)));
            }
            assertThat(versions.findLatestAvailable(List.of(new AssetVersionScope(result.assetId(), true, Set.of())))).isEmpty();
        }
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans", Integer.class)).isZero();
        assertThat(storage.objects).hasSize(6); then(events).shouldHaveNoInteractions(); then(noReview).shouldHaveNoInteractions();
    }

    /** 已发布资产不能保存草稿；拒绝发生在暂存前，原有效版本、快照和对象均保留。 */
    @Test void publishedAssetMustSubmitUpdatesDirectlyInsteadOfSavingDrafts() throws Exception {
        byte[] original = PackageTestData.sample("agent-plugin-jira"); var first = publish(original, new PublicationOptions());
        sql.update("UPDATE market_assets SET lifecycle='published',display_name='原市场快照' WHERE asset_id=?", first.assetId());
        sql.update("UPDATE market_asset_versions SET moderation_status='APPROVED',publish_result='success' WHERE version_id=?", first.versionId());
        reset(events);
        var options = draftOptions(); options.setAssetId(first.assetId());
        assertThatThrownBy(() -> draft(nextPluginVersion(first.version()), options))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThat(assets.getById(first.assetId()).getDisplayName()).isEqualTo("原市场快照");
        assertThat(versions.count()).isEqualTo(1);
        assertThat(versions.findLatestAvailable(List.of(new AssetVersionScope(first.assetId(), true, Set.of()))))
                .extracting(MarketAssetVersions::getVersionId).containsExactly(first.versionId());
        assertThat(storage.objects.get(versions.getById(first.versionId()).getFilePath()).bytes()).isEqualTo(original);
        then(events).shouldHaveNoInteractions();
    }

    /** 请求标签优先于包内标签，使用现有字段落库；去重后登记字典，原始ZIP保持不变。 */
    @Test void firstDraftPersistsExplicitNormalizedTagsInsteadOfPackageTags() throws Exception {
        var options = draftOptions(); options.setTags(List.of(" SQL检查 ", "开发编程", "SQL检查"));
        byte[] bytes = PackageTestData.sample("agent-plugin-jira");
        var result = draft(bytes, options);
        assertThat(assets.getById(result.assetId()).getTags()).isEqualTo("SQL检查,开发编程");
        assertThat(sql.queryForList("SELECT name FROM market_categories WHERE dimension IS NULL ORDER BY name", String.class))
                .containsExactlyInAnyOrder("SQL检查", "开发编程");
        assertThat(storage.objects.get(versions.getById(result.versionId()).getFilePath()).bytes()).isEqualTo(bytes);
        then(events).shouldHaveNoInteractions();
    }

    /** 尚未上架资产追加草稿时原子更新资产级标签，无版本字段变更，不触发审核或公开索引。 */
    @Test void appendingDraftUpdatesExistingDraftAssetTags() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions());
        var options = draftOptions(); options.setAssetId(first.assetId()); options.setTags(List.of("新标签", "Java"));
        var second = draft(nextPluginVersion(first.version()), options);
        assertThat(second.assetId()).isEqualTo(first.assetId());
        assertThat(assets.getById(first.assetId()).getTags()).isEqualTo("新标签,Java");
        assertThat(versions.getById(first.versionId()).getModerationStatus()).isEqualTo("DRAFT");
        assertThat(versions.count()).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
        then(events).shouldHaveNoInteractions();
    }

    /** 已发布资产即使只改变标签也不能绕过直接送审规则。 */
    @Test void publishedAssetDraftTagsCannotBypassLifecycleGuard() throws Exception {
        var first = publish(PackageTestData.sample("agent-plugin-jira"), new PublicationOptions());
        sql.update("UPDATE market_assets SET lifecycle='published',tags='线上标签' WHERE asset_id=?", first.assetId());
        reset(events);
        var options = draftOptions(); options.setAssetId(first.assetId()); options.setTags(List.of("草稿新标签"));
        assertThatThrownBy(() -> draft(nextPluginVersion(first.version()), options))
                .isInstanceOfSatisfying(BizException.class, failure -> assertThat(failure.getCode()).isEqualTo(10005));
        assertThat(assets.getById(first.assetId()).getTags()).isEqualTo("线上标签");
        assertThat(versions.count()).isEqualTo(1); assertThat(storage.objects).hasSize(1);
        then(events).shouldHaveNoInteractions();
    }

    /** 对象上传期间资产状态可能变化，锁内再次校验生命周期并补偿本次对象。 */
    @Test void rechecksDraftLifecycleAfterStagingAndCompensatesOwnedObjects() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions());
        var options = draftOptions(); options.setAssetId(first.assetId()); options.setTags(List.of("新标签"));
        var stagedAssets = spy(assets);
        willAnswer(call -> {
            sql.update("UPDATE market_assets SET lifecycle='published',tags='线上标签' WHERE asset_id=?", first.assetId());
            return call.callRealMethod();
        }).given(stagedAssets).findForUpdate(first.assetId());
        ReflectionTestUtils.setField(publications, "assets", stagedAssets);
        assertThatThrownBy(() -> draft(nextPluginVersion(first.version()), options))
                .isInstanceOfSatisfying(BizException.class, failure -> assertThat(failure.getCode()).isEqualTo(10005));
        assertThat(versions.count()).isEqualTo(1); assertThat(storage.objects).hasSize(1);
        assertThat(storage.objects.keySet()).noneMatch(key -> key.startsWith("tmp/"));
        then(events).shouldHaveNoInteractions();
    }

    /** 业务直调也拒绝缺少或非法标签，发生在暂存和数据库写入之前。 */
    @Test void invalidDraftTagsDoNotStageOrWriteAnything() throws Exception {
        byte[] bytes = PackageTestData.sample("agent-plugin-jira");
        var options = new DraftSaveOptions();
        assertThatThrownBy(() -> draft(bytes, options)).isInstanceOfSatisfying(BizException.class,
                failure -> assertThat(failure.getCode()).isEqualTo(10001));
        for (List<String> tags : List.of(List.<String>of(), List.of(" "), List.of("bad,tag"), List.of("bad，tag"),
                List.of("a".repeat(65)), List.of("SQL\u0085Java"), Collections.nCopies(21, "SQL"), Arrays.asList("SQL", null))) {
            options.setTags(tags);
            assertThatThrownBy(() -> draft(bytes, options)).isInstanceOfSatisfying(BizException.class,
                    failure -> assertThat(failure.getCode()).isEqualTo(10001));
        }
        assertEmptyPublication(); then(events).shouldHaveNoInteractions();
    }

    /** 追加草稿后续入库失败时，已有标签和旧对象一起保留，新标签/新对象均回滚。 */
    @Test void draftTagUpdateRollsBackWithVersionAndFileFailure() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions());
        var options = draftOptions(); options.setAssetId(first.assetId()); options.setTags(List.of("需回滚标签"));
        var failingFiles = spy(files); willReturn(false).given(failingFiles).saveBatch(anyCollection(), eq(100));
        ReflectionTestUtils.setField(publications, "files", failingFiles);
        assertThatThrownBy(() -> draft(nextPluginVersion(first.version()), options))
                .isInstanceOfSatisfying(BizException.class, failure -> assertThat(failure.getCode()).isEqualTo(10008));
        assertThat(assets.getById(first.assetId()).getTags()).isEqualTo("草稿标签");
        assertThat(sql.queryForObject("SELECT count(*) FROM market_categories WHERE name='需回滚标签'", Integer.class)).isZero();
        assertThat(versions.count()).isEqualTo(1); assertThat(storage.objects).hasSize(1);
        then(events).shouldHaveNoInteractions();
    }

    /** 草稿资产可追加新版本，但重复同版本（含已发布版本）不可覆盖。 */
    @Test void draftsCanAppendButCannotOverwriteAnyExistingVersion() throws Exception {
        byte[] original = PackageTestData.sample("agent-plugin-jira"); var first = draft(original, draftOptions());
        var options = draftOptions(); options.setAssetId(first.assetId());
        assertThatThrownBy(() -> draft(original, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10010));
        var next = draft(nextPluginVersion(first.version()), options);
        assertThat(next.assetId()).isEqualTo(first.assetId()); assertThat(versions.count()).isEqualTo(2);
        sql.update("UPDATE market_asset_versions SET moderation_status='APPROVED',publish_result='success' WHERE version_id=?", first.versionId());
        assertThatThrownBy(() -> draft(original, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThat(storage.objects).hasSize(2); assertThat(files.count()).isEqualTo(first.fileCount() + next.fileCount());
        assertThat(storage.objects.get(versions.getById(first.versionId()).getFilePath()).bytes()).isEqualTo(original);
        then(events).shouldHaveNoInteractions();
    }

    /** 不存在、归属不符、下架、废弃和Git资产均不能绕过已有边界。 */
    @Test void draftRejectsInvalidAssetScopeBeforeStaging() throws Exception {
        byte[] bytes = PackageTestData.sample("agent-plugin-jira"); var first = draft(bytes, draftOptions());
        var options = draftOptions(); options.setAssetId("absent");
        assertThatThrownBy(() -> draft(bytes, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10004));
        options.setAssetId(first.assetId());
        sql.update("UPDATE market_assets SET publisher_id='someone-else' WHERE asset_id=?", first.assetId());
        assertThatThrownBy(() -> draft(bytes, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10004));
        sql.update("UPDATE market_assets SET publisher_id='publisher' WHERE asset_id=?", first.assetId());
        for (String lifecycle : List.of("offline", "deprecated")) {
            sql.update("UPDATE market_assets SET lifecycle=? WHERE asset_id=?", lifecycle, first.assetId());
            assertThatThrownBy(() -> draft(bytes, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        }
        sql.update("UPDATE market_assets SET lifecycle='draft',storage_mode='git' WHERE asset_id=?", first.assetId());
        assertThatThrownBy(() -> draft(bytes, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThat(storage.objects).hasSize(1); assertThat(versions.count()).isEqualTo(1);
    }

    /** 草稿保留包名类型约束，不能更改原资产可见性或绑定无效分类。 */
    @Test void draftKeepsIdentityVisibilityAndCategoryConstraints() throws Exception {
        byte[] bytes = PackageTestData.sample("agent-plugin-jira"); var first = draft(bytes, draftOptions());
        var options = draftOptions(); options.setAssetId(first.assetId()); options.setVisibility(com.openjiuwen.common.enums.Visibility.PRIVATE);
        assertThatThrownBy(() -> draft(bytes, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10001));
        options.setVisibility(null); options.setCategoryId("absent");
        assertThatThrownBy(() -> draft(bytes, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10001));
        options.setCategoryId(null);
        byte[] otherPackage = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> draft(otherPackage, options)).isInstanceOf(PackageValidationException.class);
        assertThat(storage.objects).hasSize(1); assertThat(versions.count()).isEqualTo(1);
    }

    /** 非法ZIP和重复资产标识均不得留下本次对象或额外记录。 */
    @Test void invalidOrDuplicateFirstDraftLeavesNoAdditionalObjects() throws Exception {
        assertThatThrownBy(() -> draft(new byte[]{1,2,3}, draftOptions())).isInstanceOf(PackageValidationException.class);
        assertEmptyPublication();
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer"); draft(bytes, draftOptions());
        assertThatThrownBy(() -> draft(bytes, draftOptions())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThat(storage.objects).hasSize(1); assertThat(assets.count()).isEqualTo(1);
    }

    /** 对象失败不写数据库；文件批量入库失败回滚此前版本、资产和标签并补偿ZIP及图标。 */
    @Test void draftStorageAndDatabaseFailuresCompensateOnlyNewObjects() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer"); storage.failCopy = true;
        assertThatThrownBy(() -> draft(bytes, draftOptions())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10009));
        assertEmptyPublication(); storage.failCopy = false;
        var entries = PackageTestData.entries("skill-sql-reviewer"); var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_ARGB), "png", png); entries.put("icon.png", png.toByteArray());
        byte[] withIcon = PackageTestData.zip(entries); var failingFiles = spy(files);
        willReturn(false).given(failingFiles).saveBatch(anyCollection(), eq(100));
        ReflectionTestUtils.setField(publications, "files", failingFiles);
        assertThatThrownBy(() -> draft(withIcon, draftOptions())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10008));
        assertEmptyPublication(); then(events).shouldHaveNoInteractions();
    }

    /** 并发保存同一草稿新版本仅一条成功，失败请求清理自身目录且保留胜出者对象。 */
    @Test void concurrentDraftVersionHasOneWinnerAndNoOrphanObjects() throws Exception {
        var first = draft(PackageTestData.sample("agent-plugin-jira"), draftOptions());
        var options = draftOptions(); options.setAssetId(first.assetId()); byte[] bytes = nextPluginVersion(first.version());
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        Callable<Integer> attempt = () -> { start.await(); try { draft(bytes, options); return 200; } catch (BizException conflict) { return conflict.getCode(); } };
        try { var a = pool.submit(attempt); var b = pool.submit(attempt); start.countDown();
            assertThat(List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 10010);
        } finally { pool.shutdownNow(); }
        assertThat(versions.count()).isEqualTo(2); assertThat(storage.objects).hasSize(2);
        assertThat(storage.objects.keySet()).noneMatch(k -> k.startsWith("tmp/")); then(events).shouldHaveNoInteractions();
    }

    /** 缺少可信用户身份时在暂存对象前返回401，不能用匿名用户或包内作者替代发布者。 */
    @Test void draftMissingIdentityStopsBeforeAnyWrites() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> publications.saveDraft(null, new ByteArrayInputStream(bytes), "package.zip", draftOptions()))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10002));
        assertEmptyPublication(); then(events).shouldHaveNoInteractions();
    }

    /** 草稿保存也需要asset.publish权限，在权限不足时不得暂存对象或写业务记录。 */
    @Test void missingDraftPermissionStopsBeforeStaging() throws Exception {
        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(principal, RolePermissions.ASSET_PUBLISH);
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> draft(bytes, draftOptions()))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10003));
        assertEmptyPublication(); then(events).shouldHaveNoInteractions();
    }

    /** 草稿对象上传期间权限失效，落库前复核必须拒绝并补偿本次对象。 */
    @Test void revokedDraftPermissionBeforePersistenceCompensatesObjects() throws Exception {
        willDoNothing().willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions)
                .require(principal, RolePermissions.ASSET_PUBLISH);
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> draft(bytes, draftOptions()))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10003));
        assertEmptyPublication(); then(events).shouldHaveNoInteractions();
    }

    /** 不同用户分别保存新标识时，资产归属与版本操作者都来自各自登录身份。 */
    @Test void distinctUsersPersistTheirOwnDraftIdentity() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        var first = draft(bytes, draftOptions());
        var secondUser = new ArtifactPrincipal("second-user", null, ConsumerType.USER, "second-user");
        byte[] otherPackage = PackageTestData.sample("agent-plugin-jira");
        var second = publications.saveDraft(secondUser, new ByteArrayInputStream(otherPackage), "package.zip", draftOptions());
        assertThat(assets.getById(first.assetId()).getPublisherId()).isEqualTo("publisher");
        var asset = assets.getById(second.assetId());
        assertThat(asset.getPublisherId()).isEqualTo("second-user"); assertThat(asset.getUpdateBy()).isEqualTo("second-user");
        var version = versions.getById(second.versionId());
        assertThat(version.getCreatedBy()).isEqualTo("second-user"); assertThat(version.getUpdateBy()).isEqualTo("second-user");
        assertThat(version.getModerationStatus()).isEqualTo("DRAFT"); assertThat(version.getPublishResult()).isEqualTo("pending");
        assertThat(version.getReviewRecordId()).isNull();
        assertThat(sql.queryForObject("SELECT count(*) FROM market_review_records", Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans", Integer.class)).isZero();
        assertThat(assets.count()).isEqualTo(2); assertThat(storage.objects).hasSize(2);
        then(events).shouldHaveNoInteractions();
    }

    /** 即使拥有保存草稿权限，也不能向他人资产追加草稿；拒绝后不产生新对象或版本。 */
    @Test void loggedInUserCannotSaveDraftOnAnotherPublishersAsset() throws Exception {
        byte[] bytes = PackageTestData.sample("agent-plugin-jira");
        var first = draft(bytes, draftOptions());
        var options = draftOptions(); options.setAssetId(first.assetId());
        var other = new ArtifactPrincipal("other-user", null, ConsumerType.USER, "other-user");
        assertThatThrownBy(() -> publications.saveDraft(other, new ByteArrayInputStream(bytes), "package.zip", options))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10004));
        assertThat(versions.count()).isEqualTo(1); assertThat(storage.objects).hasSize(1);
        then(events).shouldHaveNoInteractions();
    }

    /** 可能已提交的草稿不能因确认丢失被finally误删对象。 */
    @Test void draftUnknownCommitPreservesReferencedObjects() throws Exception {
        var uncertain = new DataSourceTransactionManager(Objects.requireNonNull(sql.getDataSource())) {
            @Override protected void doCommit(DefaultTransactionStatus status) { super.doCommit(status); throw new TransactionSystemException("提交确认丢失"); }
        };
        ReflectionTestUtils.setField(publications, "transactions", uncertain);
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> draft(bytes, draftOptions())).isInstanceOf(TransactionSystemException.class);
        assertThat(versions.count()).isEqualTo(1); assertThat(versions.list().get(0).getModerationStatus()).isEqualTo("DRAFT");
        assertThat(storage.objects.keySet()).anyMatch(k -> k.startsWith("pkg/")); then(events).shouldHaveNoInteractions();
    }

    @Test void missingRealIdentityStopsBeforeStagingOrDatabaseWrites() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> publications.publish(null, new ByteArrayInputStream(bytes), "package.zip", new PublicationOptions()))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10002));
        assertEmptyPublication(); then(events).shouldHaveNoInteractions();
    }

    /** 权限不足在对象暂存和数据库写入前拒绝，不使用匿名或默认发布者继续执行。 */
    @Test void missingPublishPermissionStopsBeforeStaging() throws Exception {
        willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions).require(principal, RolePermissions.ASSET_PUBLISH);
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> publish(bytes, new PublicationOptions()))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10003));
        assertEmptyPublication(); then(events).shouldHaveNoInteractions();
    }

    /** 对象上传期间权限变化时，落库前复核失败并补偿本次对象，不能留下无权发布的版本。 */
    @Test void revokedPermissionBeforePersistenceCompensatesObjects() throws Exception {
        willDoNothing().willThrow(new BizException(CommonErrorCode.FORBIDDEN)).given(permissions)
                .require(principal, RolePermissions.ASSET_PUBLISH);
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> publish(bytes, new PublicationOptions()))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10003));
        assertEmptyPublication(); then(events).shouldHaveNoInteractions();
    }

    /** 不同用户发布不同标识时，资产、版本、审核记录和事件均采用各自登录身份。 */
    @Test void distinctUsersPersistTheirOwnPublicationIdentity() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        var first = publish(bytes, new PublicationOptions());
        var secondUser = new ArtifactPrincipal("second-user", null, ConsumerType.USER, "second-user");
        byte[] otherPackage = PackageTestData.sample("agent-plugin-jira");
        var second = publications.publish(secondUser, new ByteArrayInputStream(otherPackage), "package.zip", new PublicationOptions());
        assertThat(assets.getById(first.assetId()).getPublisherId()).isEqualTo("publisher");
        var asset = assets.getById(second.assetId());
        assertThat(asset.getPublisherId()).isEqualTo("second-user"); assertThat(asset.getUpdateBy()).isEqualTo("second-user");
        var version = versions.getById(second.versionId());
        assertThat(version.getCreatedBy()).isEqualTo("second-user"); assertThat(version.getUpdateBy()).isEqualTo("second-user");
        assertThat(sql.queryForObject("SELECT created_by FROM market_review_records WHERE review_record_id=?", String.class, second.reviewRecordId()))
                .isEqualTo("second-user");
        then(events).should().publishEvent(argThat((Object event) -> event instanceof AssetPublicationSubmittedEvent submitted
                && "second-user".equals(submitted.publisherId())));
        assertThat(assets.count()).isEqualTo(2); assertThat(storage.objects).hasSize(2);
    }

    /** 拥有发布权限也不能为其他用户资产追加版本；在写对象前按既有不泄露协议返回404。 */
    @Test void loggedInUserCannotAppendToAnotherPublishersAsset() throws Exception {
        byte[] bytes = PackageTestData.sample("agent-plugin-jira");
        var first = publish(bytes, new PublicationOptions());
        sql.update("UPDATE market_assets SET lifecycle='published' WHERE asset_id=?", first.assetId());
        var options = new PublicationOptions(); options.setAssetId(first.assetId());
        var other = new ArtifactPrincipal("other-user", null, ConsumerType.USER, "other-user"); reset(events);
        assertThatThrownBy(() -> publications.publish(other, new ByteArrayInputStream(bytes), "package.zip", options))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10004));
        assertThat(versions.count()).isEqualTo(1); assertThat(storage.objects).hasSize(1);
        then(events).shouldHaveNoInteractions();
    }

    @Test void allSixPackagesPersistPendingReviewAndExactFingerprints() throws Exception {
        for (String sample : List.of("skill-sql-reviewer", "swarmskill-sales-team", "agent-plugin-jira", "agent-mcp-weather", "agent-template-reviewer", "agent-group-data-quality")) {
            byte[] bytes = PackageTestData.sample(sample); var result = publish(bytes, new PublicationOptions());
            var asset = assets.getById(result.assetId()); var version = versions.getById(result.versionId());
            assertThat(result.assetId()).matches("[0-7][0-9A-HJKMNP-TV-Z]{25}"); assertThat(asset.getPublisherId()).isEqualTo("publisher");
            assertThat(asset.getLifecycle()).isEqualTo("draft"); assertThat(asset.getVisibility()).isEqualTo("public");
            assertThat(version.getModerationStatus()).isEqualTo("PENDING"); assertThat(version.getPublishResult()).isEqualTo("pending");
            assertThat(result.size()).isEqualTo(bytes.length); assertThat(version.getArtifactSha256()).isEqualTo(result.sha256());
            assertThat(storage.objects.get(version.getFilePath()).bytes()).isEqualTo(bytes);
            assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_files WHERE version_id=?", Integer.class, result.versionId())).isEqualTo(result.fileCount());
            assertThat(sql.queryForObject("SELECT status FROM market_review_records WHERE review_record_id=?", String.class, result.reviewRecordId())).isEqualTo("scanning");
            assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_scans WHERE version_id=? AND status='pending' AND endpoint_id IS NULL AND started_at IS NULL AND finished_at IS NULL", Integer.class, result.versionId())).isEqualTo(1);
            assertThat(files.list().stream().filter(f -> result.versionId().equals(f.getVersionId()))).allSatisfy(f -> {
                assertThat(f.getFileSha256()).matches("[a-f0-9]{64}"); assertThat(Long.parseLong(f.getFileSize())).isNotNegative();
            });
        }
        assertThat(storage.objects).hasSize(6); assertThat(assets.count()).isEqualTo(6);
        then(events).should(times(6)).publishEvent(any(AssetPublicationSubmittedEvent.class));
    }

    @Test void newVersionPreservesPublishedSnapshotAndDuplicateNeverOverwrites() throws Exception {
        byte[] original = PackageTestData.sample("agent-plugin-jira"); var first = publish(original, new PublicationOptions());
        sql.update("UPDATE market_assets SET lifecycle='published',display_name='原市场快照' WHERE asset_id=?", first.assetId());
        sql.update("UPDATE market_asset_versions SET moderation_status='APPROVED',publish_result='success' WHERE version_id=?", first.versionId());
        var options = new PublicationOptions(); options.setAssetId(first.assetId()); options.setChangelog("追加版本");
        byte[] next = nextPluginVersion(first.version()); var result = publish(next, options);
        assertThat(result.assetId()).isEqualTo(first.assetId()); assertThat(result.version()).isEqualTo("9.8.7");
        assertThat(assets.getById(first.assetId()).getDisplayName()).isEqualTo("原市场快照");
        assertThat(assets.getById(first.assetId()).getLifecycle()).isEqualTo("published");
        assertThat(versions.getById(first.versionId()).getPublishResult()).isEqualTo("success");
        assertThatThrownBy(() -> publish(next, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10010));
        assertThat(storage.objects).hasSize(2); assertThat(versions.count()).isEqualTo(2);
        assertThat(storage.objects.get(versions.getById(first.versionId()).getFilePath()).bytes()).isEqualTo(original);
    }

    @Test void firstPublishNameConflictAndInvalidZipLeaveNoExtraObjects() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer"); publish(bytes, new PublicationOptions());
        assertThatThrownBy(() -> publish(bytes, new PublicationOptions())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        assertThatThrownBy(() -> publish(new byte[]{1,2,3}, new PublicationOptions())).isInstanceOf(PackageValidationException.class);
        assertThat(storage.objects).hasSize(1); assertThat(assets.count()).isEqualTo(1);
    }

    @Test void objectFailureWritesNoBusinessRows() throws Exception {
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer"); storage.failCopy = true;
        assertThatThrownBy(() -> publish(bytes, new PublicationOptions())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10009)); assertEmptyPublication();
    }

    @Test void failureAfterAllWritesRollsBackTablesAndOwnedObjects() throws Exception {
        willThrow(new IllegalStateException("模拟事务事件失败")).given(events).publishEvent(any(AssetPublicationSubmittedEvent.class));
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> publish(bytes, new PublicationOptions())).isInstanceOf(IllegalStateException.class); assertEmptyPublication();
    }

    @Test void beforeCommitFailureCompensatesInsteadOfLeavingDanglingObject() throws Exception {
        willAnswer(call -> { TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            /** 模拟提交前监听器写入失败。 */
            @Override public void beforeCommit(boolean readOnly) { throw new IllegalStateException("提交前失败"); }
        }); return null; }).given(events).publishEvent(any(AssetPublicationSubmittedEvent.class));
        byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> publish(bytes, new PublicationOptions())).isInstanceOf(IllegalStateException.class); assertEmptyPublication();
    }

    @Test void unknownCommitOutcomePreservesObjectsForReconciliation() throws Exception {
        var uncertain = new DataSourceTransactionManager(Objects.requireNonNull(sql.getDataSource())) {
            /** 已提交但丢失确认，调用方不能据此删除对象。 */
            @Override protected void doCommit(DefaultTransactionStatus status) { super.doCommit(status); throw new TransactionSystemException("提交确认丢失"); }
        };
        ReflectionTestUtils.setField(publications, "transactions", uncertain); byte[] bytes = PackageTestData.sample("skill-sql-reviewer");
        assertThatThrownBy(() -> publish(bytes, new PublicationOptions())).isInstanceOf(TransactionSystemException.class);
        assertThat(versions.count()).isEqualTo(1); assertThat(storage.objects.keySet()).anyMatch(k -> k.startsWith("pkg/"));
        assertThat(storage.objects.keySet()).anyMatch(k -> k.startsWith("tmp/"));
    }

    @Test void cannotAppendToDraftOrChangeExistingVisibility() throws Exception {
        byte[] bytes = PackageTestData.sample("agent-plugin-jira"); var first = publish(bytes, new PublicationOptions()); var options = new PublicationOptions(); options.setAssetId(first.assetId());
        assertThatThrownBy(() -> publish(bytes, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10005));
        sql.update("UPDATE market_assets SET lifecycle='published' WHERE asset_id=?", first.assetId()); options.setVisibility(com.openjiuwen.common.enums.Visibility.PRIVATE);
        assertThatThrownBy(() -> publish(bytes, options)).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10001));
        assertThat(storage.objects).hasSize(1); assertThat(versions.count()).isEqualTo(1);
    }

    @Test void concurrentSameVersionHasOneWinnerAndKeepsItsObject() throws Exception {
        var first = publish(PackageTestData.sample("agent-plugin-jira"), new PublicationOptions()); sql.update("UPDATE market_assets SET lifecycle='published' WHERE asset_id=?", first.assetId());
        var options = new PublicationOptions(); options.setAssetId(first.assetId()); byte[] bytes = nextPluginVersion(first.version());
        var pool = Executors.newFixedThreadPool(2); var start = new CountDownLatch(1);
        Callable<Integer> attempt = () -> { start.await(); try { publish(bytes, options); return 200; } catch (BizException conflict) { return conflict.getCode(); } };
        try { var a = pool.submit(attempt); var b = pool.submit(attempt); start.countDown();
            assertThat(List.of(a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 10010);
        } finally { pool.shutdownNow(); }
        assertThat(versions.count()).isEqualTo(2); assertThat(storage.objects).hasSize(2); assertThat(storage.objects.keySet()).noneMatch(k -> k.startsWith("tmp/"));
    }

    @Test void optionalPngIsStoredAndFingerprintedWithoutFileContentsInResponse() throws Exception {
        var entries = PackageTestData.entries("skill-sql-reviewer"); var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_ARGB), "png", png); entries.put("icon.png", png.toByteArray());
        var result = publish(PackageTestData.zip(entries), new PublicationOptions()); assertThat(storage.objects).hasSize(2);
        String key = versions.getById(result.versionId()).getFilePath();
        assertThat(key).matches("pkg/" + result.assetId() + "/" + result.version().replace(".", "\\.") + "/[a-f0-9-]{36}/package\\.zip");
        assertThat(storage.objects.get(StorageKeyBuilder.iconForPackage(key)).bytes()).isEqualTo(png.toByteArray());
        assertThat(sql.queryForObject("SELECT count(*) FROM market_asset_files WHERE version_id=? AND is_icon=1 AND content_type='image/png'", Integer.class, result.versionId())).isEqualTo(1);
    }

    /** 完整闭环：上传、真实内置扫描通过、人工审核通过后资产发布并刷新版本状态。 */
    @Test void uploadedPackageScansThenApprovesAndPublishesAsset() throws Exception {
        var executor = new ReviewScanExecutorConfig().reviewScanExecutor(new TraceTaskDecorator(), 1, 1, 10);
        executor.initialize();
        var locks = mock(DistributedLock.class);
        given(locks.tryLockAutoRenewal(anyString(), anyLong())).willReturn("review-owner");
        var scanner = new BuiltInCodeScanner(files, versions, assets, inspectionEngine, storage);
        var workflow = scanWorkflow(executor, scanner, locks);
        try (var context = scanEvents(workflow)) {
            var submitted = publish(PackageTestData.sample("skill-sql-reviewer"), new PublicationOptions());
            executor.submit(() -> { }).get(10, TimeUnit.SECONDS);
            assertThat(sql.queryForObject("SELECT status FROM market_review_records WHERE review_record_id=?",
                    String.class, submitted.reviewRecordId())).isEqualTo("pending");
            assertThat(sql.queryForObject("SELECT status FROM market_asset_scans WHERE run_id=?",
                    String.class, submitted.reviewRecordId())).isEqualTo("done");

            workflow.approve(submitted.reviewRecordId(), "reviewer-1");

            assertThat(sql.queryForObject("SELECT status FROM market_review_records WHERE review_record_id=?",
                    String.class, submitted.reviewRecordId())).isEqualTo("approved");
            assertThat(versions.getById(submitted.versionId()).getModerationStatus()).isEqualTo("APPROVED");
            assertThat(versions.getById(submitted.versionId()).getPublishResult()).isEqualTo("success");
            assertThat(assets.getById(submitted.assetId()).getLifecycle()).isEqualTo("published");
        } finally {
            executor.shutdown();
        }
    }

    /** 完整闭环：上传、真实内置扫描通过后人工驳回，版本发布失败且资产保持草稿。 */
    @Test void uploadedPackageCanBeRejectedAfterScanAndMarksPublishFailed() throws Exception {
        var executor = new ReviewScanExecutorConfig().reviewScanExecutor(new TraceTaskDecorator(), 1, 1, 10);
        executor.initialize();
        var locks = mock(DistributedLock.class);
        given(locks.tryLockAutoRenewal(anyString(), anyLong())).willReturn("review-owner");
        var scanner = new BuiltInCodeScanner(files, versions, assets, inspectionEngine, storage);
        var workflow = scanWorkflow(executor, scanner, locks);
        try (var context = scanEvents(workflow)) {
            var submitted = publish(PackageTestData.sample("skill-sql-reviewer"), new PublicationOptions());
            executor.submit(() -> { }).get(10, TimeUnit.SECONDS);

            workflow.reject(submitted.reviewRecordId(), "reviewer-1", "内容需要修改");

            assertThat(sql.queryForObject("SELECT status FROM market_review_records WHERE review_record_id=?",
                    String.class, submitted.reviewRecordId())).isEqualTo("rejected");
            assertThat(sql.queryForObject("SELECT reject_reason FROM market_review_records WHERE review_record_id=?",
                    String.class, submitted.reviewRecordId())).isEqualTo("内容需要修改");
            assertThat(versions.getById(submitted.versionId()).getModerationStatus()).isEqualTo("REJECTED");
            assertThat(versions.getById(submitted.versionId()).getPublishResult()).isEqualTo("failed");
            assertThat(assets.getById(submitted.assetId()).getLifecycle()).isEqualTo("draft");
        } finally {
            executor.shutdown();
        }
    }

    /** 所有业务子表与对象均须无残留。 */
    private void assertEmptyPublication() {
        for (String table : List.of("market_assets", "market_asset_versions", "market_asset_files", "market_categories", "market_review_records", "market_asset_scans"))
            assertThat(sql.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
        assertThat(storage.objects).isEmpty();
    }
    /** 同时更新外层plugin与内层manifest，遵守包内版本一致性规则。 */
    private byte[] nextPluginVersion(String original) throws IOException {
        var entries = PackageTestData.entries("agent-plugin-jira");
        entries.replaceAll((path,bytes) -> path.endsWith(".yaml") || path.endsWith(".json") ? new String(bytes,StandardCharsets.UTF_8).replace(original,"9.8.7").getBytes(StandardCharsets.UTF_8) : bytes);
        return PackageTestData.zip(entries);
    }

    /** 保留一次目标许可与元数据所有权语义，隔离真实存储传输。 */
    private static final class MemoryStorage implements StorageService {
        private final Map<String,Entry> objects = new ConcurrentHashMap<>(); private boolean failCopy;
        private record Entry(byte[] bytes, String type, Map<String,String> attributes) { }
        @Override public void upload(String key, InputStream input, long size, String type, Map<String,String> metadata) {
            try { byte[] bytes=input.readAllBytes(); assertThat(bytes.length).isEqualTo(size); put(key,new Entry(bytes,type,Map.copyOf(metadata))); }
            catch(IOException failure) { throw new UncheckedIOException(failure); }
        }
        @Override public void uploadFresh(StorageWriteScope.Target target, InputStream input, long size, String type, Map<String,String> metadata) { upload(target.claim(),input,size,type,metadata); }
        @Override public void copyFresh(String source, StorageWriteScope.Target target, Map<String,String> metadata) {
            if(failCopy) throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE); StorageService.super.copyFresh(source,target,metadata);
        }
        @Override public void copy(String source,String target,Map<String,String> metadata) {
            if(failCopy) throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE); var entry=require(source); put(target,new Entry(entry.bytes(),entry.type(),Map.copyOf(metadata)));
        }
        private Entry require(String key) { var value=objects.get(key); if(value==null) throw new BizException(CommonErrorCode.NOT_FOUND); return value; }
        private void put(String key,Entry entry) { if(objects.putIfAbsent(key,entry)!=null) throw new BizException(CommonErrorCode.VERSION_EXISTS); }
        @Override public StorageMetadata metadata(String key) { var e=require(key); return new StorageMetadata(e.bytes().length,e.type(),"etag",Instant.now(),e.attributes()); }
        @Override public boolean exists(String key) { return objects.containsKey(key); }
        @Override public InputStream open(String key,String range) { return new ByteArrayInputStream(require(key).bytes()); }
        @Override public void delete(String key) { objects.remove(key); }
        @Override public URI presign(String key,String name) { throw new UnsupportedOperationException("发布不签下载链接"); }
        @Override public StoragePage list(String prefix,String cursor) { throw new UnsupportedOperationException("发布不扫描桶"); }
    }
}
