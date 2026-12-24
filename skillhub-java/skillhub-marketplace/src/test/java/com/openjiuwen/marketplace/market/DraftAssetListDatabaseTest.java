package com.openjiuwen.marketplace.market;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.common.data.entity.MarketCategories;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.mapper.MarketAssetsMapper;
import com.openjiuwen.common.data.mapper.MarketAssetVersionsMapper;
import com.openjiuwen.common.data.query.AssetVersionScope;
import com.openjiuwen.common.data.service.MarketCategoriesService;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.AssetAccessEvaluator;
import com.openjiuwen.marketplace.service.impl.MarketAssetsServiceImpl;
import com.openjiuwen.marketplace.service.impl.MarketAssetVersionsServiceImpl;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 使用现有生产DDL和真实Mapper验证草稿及废弃管理分页，数据仅写独立内存库。 */
class DraftAssetListDatabaseTest {
    private JdbcTemplate sql;
    private SqlSessionTemplate sessions;
    private MarketAssetsServiceImpl assets;
    private MarketAssetVersionsServiceImpl versions;
    private MarketAssetReadService reads;
    private TransactionTemplate transaction;
    private int sequence;
    private final ArtifactPrincipal author = new ArtifactPrincipal("u1", null, ConsumerType.USER, "u1");

    /** 直接以现有用户、资产和版本DDL验证复杂SQL及公共分页插件，不修改生产表结构。 */
    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        sql = new JdbcTemplate(source);
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("db/init-ddl.sql"))) root = root.getParent();
        String ddl = Files.readString(Objects.requireNonNull(root).resolve("db/init-ddl.sql"));
        for (String table : List.of("users", "market_assets", "market_asset_versions")) {
            var match = Pattern.compile("CREATE TABLE `" + table + "` \\(.*?\\) ENGINE=.*?;", Pattern.DOTALL).matcher(ddl);
            assertThat(match.find()).isTrue(); sql.execute(match.group().replace("bigint unsigned", "bigint"));
        }
        var pagination = new MybatisPlusInterceptor(); pagination.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(new MybatisConfiguration());
        factory.setPlugins(pagination);
        factory.setMapperLocations(new ClassPathResource("mapper/MarketAssetsMapper.xml"), new ClassPathResource("mapper/MarketAssetVersionsMapper.xml"));
        sessions = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        assets = bind(new MarketAssetsServiceImpl(), MarketAssetsMapper.class);
        versions = bind(new MarketAssetVersionsServiceImpl(), MarketAssetVersionsMapper.class);
        var categories = mock(MarketCategoriesService.class); var users = mock(UsersService.class);
        given(categories.listByIds(anyCollection())).willReturn(List.of(MarketCategories.builder().categoryId("c1").name("开发").build()));
        given(users.getById(anyString())).willAnswer(call -> Users.builder().userId(call.getArgument(0)).name("作者").build());
        reads = new MarketAssetReadService(assets, categories, users, mock(AssetAccessEvaluator.class), versions);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source)); transaction.setReadOnly(true);
    }

    /** 所有测试数据及表仅存在本用例内存库中。 */
    @AfterEach void close() { if (sql != null) sql.execute("SHUTDOWN"); }

    /** 注入真实共享表Mapper，不用成功桩替代筛选、COUNT或窗口排名。 */
    private <S extends ServiceImpl<?, ?>> S bind(S service, Class<?> mapper) {
        ReflectionTestUtils.setField(service, "baseMapper", sessions.getMapper(mapper)); return service;
    }

    /** 创建必需资产字段，标签仍使用当前资产表字段。 */
    private void asset(String id, String publisher, String lifecycle, String visibility, String tags) {
        var time = LocalDateTime.of(2026, 12, 23, 0, 0);
        sql.update("INSERT INTO market_assets(asset_id,name,display_name,description,publisher_id,asset_type,category_id,tags,visibility,lifecycle,create_time,update_time) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                id, id, id, "资产简介", publisher, "skill", "c1", tags, visibility, lifecycle, time, time);
    }

    /** 创建不同版本和时间；版本号独立递增，不依赖版本号排序来选择草稿。 */
    private void version(String id, String assetId, String status, String result, String reviewId, int minute) {
        var time = LocalDateTime.of(2026, 12, 23, 0, 0).plusMinutes(minute);
        sql.update("INSERT INTO market_asset_versions(version_id,asset_id,version,file_path,file_size,artifact_sha256,moderation_status,publish_result,review_record_id,create_time,update_time) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                id, assetId, "1.0." + sequence++, "pkg/" + assetId + "/1.0.0/package.zip", 100, "a".repeat(64), status, result, reviewId, time, time);
    }

    /** 草稿查询采用同一只读事务装配结果，模拟生产代理的事务边界。 */
    private MarketAssetPage drafts(ArtifactPrincipal principal, MarketAssetQuery query) {
        return Objects.requireNonNull(transaction.execute(status -> reads.drafts(principal, query)));
    }

    /** 默认草稿查询仍复用原有分页参数。 */
    private MarketAssetQuery draftQuery() { var query = new MarketAssetQuery(); query.setLifecycle(Lifecycle.DRAFT); return query; }

    /** 废弃列表不需要有效版本，权限按当前数据库角色收敛到本人；筛选和COUNT均先于分页。 */
    @Test void deprecatedSupportsOwnerAndAdminScopesWithoutAvailableVersions() {
        var userService = (UsersService) ReflectionTestUtils.getField(reads, "users");
        var current = Users.builder().userId("u1").name("Alice").roleCode("USER").status("active").build();
        given(userService.getById("u1")).willReturn(current);
        var time = LocalDateTime.of(2026, 12, 23, 0, 0);
        sql.update("INSERT INTO users(user_id,provider,provider_user_id,login,name,create_time,update_time) VALUES('u1','github','1','one','Alice',?,?),('u2','github','2','two','Bob',?,?)",
                time, time, time, time);
        given(userService.listByIds(anyCollection())).willReturn(List.of(current, Users.builder().userId("u2").name("Bob").build()));
        asset("own-a", "u1", "deprecated", "private", "SQL");
        asset("own-b", "u1", "deprecated", "public", "SQL"); version("pending", "own-b", "PENDING", "pending", "r", 1);
        asset("other", "u2", "deprecated", "private", "Java"); version("rejected", "other", "REJECTED", "failed", null, 2);
        asset("published", "u1", "published", "public", "SQL"); version("success", "published", "APPROVED", "success", null, 3);
        asset("offline", "u1", "offline", "public", "SQL"); asset("draft", "u1", "draft", "private", "SQL");
        var query = new MarketAssetQuery(); query.setLifecycle(Lifecycle.DEPRECATED); query.setPageSize(1L);
        var page = transaction.execute(status -> reads.deprecated(author, query));
        assertThat(page.getTotal()).isEqualTo(2); assertThat(page.getRecords()).extracting(MarketAssetCard::assetId).containsExactly("own-a");
        assertThat(page.getRecords().get(0).versionId()).isNull();
        query.setPageNum(2L); page = transaction.execute(status -> reads.deprecated(author, query));
        assertThat(page.getRecords().get(0).versionId()).isEqualTo("pending");
        assertThat(page.getRecords().get(0).lifecycle()).isEqualTo(Lifecycle.DEPRECATED);
        query.setPageNum(3L); page = transaction.execute(status -> reads.deprecated(author, query));
        assertThat(page.getRecords()).isEmpty(); assertThat(page.getTotal()).isEqualTo(2);
        query.setPageNum(1L); query.setPublisherName("Bob");
        assertThat(reads.deprecated(author, query).getTotal()).isZero();
        current.setRoleCode("SYSTEM_ADMIN");
        assertThat(reads.deprecated(author, query).getRecords()).extracting(MarketAssetCard::assetId).containsExactly("other");
        query.setPublisherName(null); assertThat(reads.deprecated(author, query).getTotal()).isEqualTo(3);
        query.setTags(List.of("SQL")); query.setCategoryId("c1"); query.setAssetType(AssetType.SKILL); query.setKeyword("资产简介");
        assertThat(reads.deprecated(author, query).getTotal()).isEqualTo(2);
        current.setStatus("disabled");
        assertThatThrownBy(() -> reads.deprecated(author, query)).isInstanceOf(BizException.class);
    }

    /** 名称筛选不能代替可信归属；同名他人、已送审版本都不能混入，COUNT在分页之前完成。 */
    @Test void publisherNameNeverBroadensDraftOwnership() {
        var time = LocalDateTime.of(2026, 12, 23, 0, 0);
        for (String user : List.of("u1", "u2")) {
            sql.update("INSERT INTO users(user_id,provider,provider_user_id,login,name,create_time,update_time) VALUES(?,?,?,?,?,?,?)",
                    user, "github", user, user, "作者", time, time);
        }
        asset("own-a", "u1", "draft", "private", "SQL"); version("v1", "own-a", "DRAFT", "pending", null, 1);
        asset("own-b", "u1", "draft", "public", "SQL"); version("v2", "own-b", "DRAFT", "pending", null, 2);
        asset("other", "u2", "draft", "private", "SQL"); version("v3", "other", "DRAFT", "pending", null, 3);
        asset("submitted", "u1", "draft", "private", "SQL"); version("v4", "submitted", "PENDING", "pending", "r1", 4);
        var query = draftQuery(); query.setPublisherName(" 作者 "); query.setPageSize(1L);
        var result = drafts(author, query);
        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getRecords()).extracting(MarketAssetCard::assetId).containsExactly("own-b");
        query.setPageNum(2L);
        assertThat(drafts(author, query).getRecords()).extracting(MarketAssetCard::assetId).containsExactly("own-a");
        query.setPageNum(3L); result = drafts(author, query);
        assertThat(result.getRecords()).isEmpty(); assertThat(result.getTotal()).isEqualTo(2);
        sql.update("UPDATE users SET name='其他作者' WHERE user_id='u2'");
        query.setPageNum(1L); query.setPublisherName("其他作者");
        assertThat(drafts(author, query).getTotal()).isZero();
        query.setPublisherName(" \t ");
        assertThat(drafts(author, query).getTotal()).isEqualTo(2);
    }

    /** 仅返回本人新建草稿资产，排除已发布资产的历史草稿和已提交审核资产。 */
    @Test void returnsOnlyOwnNewDraftAssetsWithoutLeakingPublishedOrSubmittedAssets() {
        asset("private-draft", "u1", "draft", "private", "SQL,Java");
        version("d1", "private-draft", "DRAFT", "pending", null, 1);
        version("d2", "private-draft", "DRAFT", "pending", null, 2);
        asset("submitted", "u1", "draft", "private", "SQL");
        version("old-draft", "submitted", "DRAFT", "pending", null, 2);
        version("pending", "submitted", "PENDING", "pending", "r1", 9);
        asset("published", "u1", "published", "public", "线上标签");
        version("released", "published", "APPROVED", "success", null, 1);
        version("next-draft", "published", "DRAFT", "pending", null, 4);
        asset("other", "u2", "draft", "private", "其他标签");
        version("other-draft", "other", "DRAFT", "pending", null, 10);
        var result = drafts(author, draftQuery());
        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getRecords()).extracting(MarketAssetCard::versionId).containsExactly("d2");
        assertThat(result.getRecords()).extracting(MarketAssetCard::lifecycle).containsOnly(Lifecycle.DRAFT);
        assertThat(result.getRecords().get(0).tags()).containsExactly("SQL", "Java");
        assertThat(result.isDegraded()).isFalse();
        assertThat(versions.findLatestAvailable(List.of(new AssetVersionScope("published", true, Set.of()))))
                .extracting(v -> v.getVersionId()).containsExactly("released");
        var other = new ArtifactPrincipal("u2", null, ConsumerType.USER, "u2");
        assertThat(drafts(other, draftQuery()).getRecords()).extracting(MarketAssetCard::assetId).containsExactly("other");
    }

    /** 仅资产为draft不够，待审核、已送审及错误发布结果都不能混入草稿结果。 */
    @Test void filtersVersionStatesBeforeCountingAndDoesNotExpandNormalMarket() {
        asset("valid", "u1", "draft", "public", "SQL"); version("valid-v", "valid", "DRAFT", "pending", null, 1);
        asset("pending", "u1", "draft", "public", "SQL"); version("pending-v", "pending", "PENDING", "pending", "r1", 2);
        asset("reviewed", "u1", "draft", "public", "SQL"); version("reviewed-v", "reviewed", "DRAFT", "pending", "r2", 3);
        asset("failed", "u1", "draft", "public", "SQL"); version("failed-v", "failed", "DRAFT", "failed", null, 4);
        asset("rejected", "u1", "draft", "public", "SQL"); version("rejected-v", "rejected", "REJECTED", "pending", null, 5);
        asset("released", "u1", "published", "public", "SQL"); version("released-v", "released", "APPROVED", "success", "r3", 6);
        asset("empty", "u1", "draft", "private", "SQL");
        var result = drafts(author, draftQuery());
        assertThat(result.getTotal()).isEqualTo(1); assertThat(result.getRecords()).extracting(MarketAssetCard::assetId).containsExactly("valid");
        assertThat(assets.findMarketPage(new Page<>(1, 10), new MarketAssetQuery().criteria(true)).getRecords())
                .extracting(a -> a.getAssetId()).containsExactly("released");
    }

    /** 草稿无Top50限制，多版本不重复计数，超出末页保留total。 */
    @Test void pagesBeyondFiftyWithStableOrderAndAccurateAssetCount() {
        for (int i = 0; i < 65; i++) {
            String id = String.format("a%03d", i); asset(id, "u1", "draft", "private", "SQL");
            version("new-" + id, id, "DRAFT", "pending", null, i + 1);
            version("old-" + id, id, "DRAFT", "pending", null, 0);
        }
        var query = draftQuery(); query.setPageSize(10L); query.setPageNum(6L);
        var page = drafts(author, query);
        assertThat(page.getTotal()).isEqualTo(65); assertThat(page.getPages()).isEqualTo(7);
        assertThat(page.getRecords()).hasSize(10).extracting(MarketAssetCard::assetId).startsWith("a014").endsWith("a005");
        query.setPageNum(7L); assertThat(drafts(author, query).getRecords()).hasSize(5);
        query.setPageNum(8L); page = drafts(author, query);
        assertThat(page.getTotal()).isEqualTo(65); assertThat(page.getRecords()).isEmpty();
    }

    /** 与正常市场复用标签字面匹配及LIKE转义，分类、类型和归属仍在COUNT之前生效。 */
    @Test void supportsScalarTagAndLiteralKeywordFiltersWithoutBroadeningOwnership() {
        asset("exact", "u1", "draft", "private", " C++ ， SQL,[x] "); version("e", "exact", "DRAFT", "pending", null, 1);
        asset("partial", "u1", "draft", "private", "C++,SQLPlus,[x]"); version("p", "partial", "DRAFT", "pending", null, 2);
        asset("type", "u1", "draft", "private", "C++,SQL,[x]"); version("t", "type", "DRAFT", "pending", null, 3);
        sql.update("UPDATE market_assets SET asset_type='agent-mcp' WHERE asset_id='type'");
        asset("other", "u2", "draft", "private", "C++,SQL,[x]"); version("o", "other", "DRAFT", "pending", null, 4);
        sql.update("UPDATE market_assets SET display_name=?", "100%_SQL!");
        var query = draftQuery(); query.setCategoryId("c1"); query.setAssetType(AssetType.SKILL);
        query.setTags(List.of("C++", "SQL", "[x]")); query.setKeyword("100%_SQL!");
        assertThat(drafts(author, query).getRecords()).extracting(MarketAssetCard::assetId).containsExactly("exact");
        query.setCategoryId("' OR 1=1 --"); assertThat(drafts(author, query).getTotal()).isZero();
        query.setCategoryId(null); query.setKeyword("' OR 1=1 --"); assertThat(drafts(author, query).getTotal()).isZero();
    }

    /** 同一创建时间按版本ID倒序选择，不以语义版本号最大值替代最新草稿。 */
    @Test void selectsDraftByCreationTimeAndIdInsteadOfVersionNumber() {
        asset("a", "u1", "draft", "private", null);
        version("v-a", "a", "DRAFT", "pending", null, 1); version("v-b", "a", "DRAFT", "pending", null, 1);
        sql.update("UPDATE market_asset_versions SET version='99.0.0' WHERE version_id='v-a'");
        sql.update("UPDATE market_asset_versions SET version='1.0.0' WHERE version_id='v-b'");
        var page = drafts(author, draftQuery()); assertThat(page.getTotal()).isEqualTo(1);
        var card = page.getRecords().get(0); assertThat(card.versionId()).isEqualTo("v-b");
        assertThat(card.version()).isEqualTo("1.0.0"); assertThat(card.tags()).isEmpty();
    }

    /** 空身份、空范围及超大范围按公共边界拒绝或返回空，不能产生全库草稿查询。 */
    @Test void protectsMissingPublisherAndBoundedVersionLookup() {
        assertThatThrownBy(() -> assets.findDraftPage(new Page<>(1, 10), draftQuery().criteria(true), null))
                .isInstanceOf(BizException.class);
        assertThat(versions.findLatestDrafts(List.of())).isEmpty();
        assertThatThrownBy(() -> versions.findLatestDrafts(java.util.Collections.nCopies(101, "a"))).isInstanceOf(BizException.class);
        assertThat(drafts(author, draftQuery()).getRecords()).isEmpty();
    }
}
