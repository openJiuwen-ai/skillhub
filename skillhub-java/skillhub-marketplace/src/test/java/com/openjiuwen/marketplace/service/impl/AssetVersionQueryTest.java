package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.PublishResult;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.mapper.MarketAssetVersionsMapper;
import com.openjiuwen.common.data.query.AssetVersionScope;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

/** 在 H2 MySQL 模式执行实际 Mapper XML，验证窗口排序、授权范围和状态过滤的组合语义。 */
class AssetVersionQueryTest {
    private SqlSession session;
    private MarketAssetVersionsMapper mapper;
    private MarketAssetVersionsServiceImpl service;

    /** 每项测试创建独立内存库，使用生产 Mapper，不连接远程 MySQL。 */
    @BeforeEach
    void setup() throws Exception {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        String resource = "mapper/MarketAssetVersionsMapper.xml";
        try (InputStream input = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream(resource))) {
            new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession(true);
        mapper = session.getMapper(MarketAssetVersionsMapper.class);
        service = new MarketAssetVersionsServiceImpl();
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        try (var statement = session.getConnection().createStatement()) {
            statement.execute("""
                    CREATE TABLE market_asset_versions (
                        version_id VARCHAR(50) PRIMARY KEY, asset_id VARCHAR(50), version VARCHAR(50), changelog CLOB,
                        file_path CLOB, file_size BIGINT, artifact_sha256 VARCHAR(64), moderation_status VARCHAR(16),
                        publish_result VARCHAR(32), review_record_id VARCHAR(50), created_by VARCHAR(50),
                        create_time TIMESTAMP, update_by VARCHAR(50), update_time TIMESTAMP
                    )
                    """);
        }
    }

    /** 会话关闭后内存库随连接释放。 */
    @AfterEach
    void close() { if (session != null) session.close(); }

    /** 直接插入测试数据，避免依赖 BaseMapper 的 ID 与自动填充策略。 */
    private void insert(String id, String assetId, String version, String status, String result, int hour) throws Exception {
        try (var statement = session.getConnection().prepareStatement("""
                INSERT INTO market_asset_versions (version_id, asset_id, version, moderation_status, publish_result, create_time)
                VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, id);
            statement.setString(2, assetId);
            statement.setString(3, version);
            statement.setString(4, status);
            statement.setString(5, result);
            statement.setObject(6, LocalDateTime.of(2026, 1, 1, hour, 0));
            statement.executeUpdate();
        }
    }

    /** 通过真实 SQL 获取对外版本，状态编码与生产服务使用相同枚举。 */
    private List<MarketAssetVersions> available(List<AssetVersionScope> scopes) {
        return service.findLatestAvailable(scopes);
    }

    @Test @DisplayName("待审、驳回、发布失败和版本下架均被跳过，回退旧有效版本")
    void skipsUnavailableVersions() throws Exception {
        insert("valid", "a", "1.0.0", "APPROVED", "success", 1);
        insert("offline", "a", "2.0.0", "APPROVED", "offline", 2);
        insert("failed", "a", "3.0.0", "APPROVED", "failed", 3);
        insert("rejected", "a", "4.0.0", "REJECTED", "failed", 4);
        insert("pending", "a", "5.0.0", "PENDING", "pending", 5);
        assertThat(available(List.of(new AssetVersionScope("a", true, Set.of()))))
                .extracting(MarketAssetVersions::getVersionId).containsExactly("valid");
    }

    @Test @DisplayName("授权范围在排名前生效，最新未授权时仍返回旧授权版本")
    void filtersScopeBeforeRanking() throws Exception {
        insert("allowed", "a", "1.0.0", "APPROVED", "success", 1);
        insert("other", "a", "2.0.0", "APPROVED", "success", 2);
        assertThat(available(List.of(new AssetVersionScope("a", false, Set.of("allowed")))))
                .extracting(MarketAssetVersions::getVersionId).containsExactly("allowed");
    }

    @Test @DisplayName("相同创建时间按ID倒序，版本号字符串大小不会决定对外版本")
    void usesCreationTimeAndStableTieBreak() throws Exception {
        insert("a1", "a", "99.0.0", "APPROVED", "success", 1);
        insert("a2", "a", "1.0.0", "APPROVED", "success", 1);
        insert("b1", "b", "9.0.0", "APPROVED", "success", 1);
        insert("b2", "b", "1.0.0", "APPROVED", "success", 2);
        assertThat(available(List.of(new AssetVersionScope("a", true, Set.of()), new AssetVersionScope("b", true, Set.of()))))
                .extracting(MarketAssetVersions::getVersionId).containsExactlyInAnyOrder("a2", "b2");
    }

    @Test @DisplayName("空范围、空指定版本集合和跨资产版本ID均不能放宽查询")
    void emptyAndForeignScopesAreClosed() throws Exception {
        insert("va", "a", "1.0.0", "APPROVED", "success", 1);
        insert("vb", "b", "1.0.0", "APPROVED", "success", 1);
        assertThat(available(List.of())).isEmpty();
        assertThat(mapper.selectLatestWithinScopes(List.of(), false,
                ModerationStatus.APPROVED.getCode(), PublishResult.SUCCESS.getCode())).isEmpty();
        assertThat(available(List.of(new AssetVersionScope("a", false, Set.of())))).isEmpty();
        assertThat(available(List.of(new AssetVersionScope("a", false, Set.of("vb"))))).isEmpty();
    }

    @Test @DisplayName("一个资产的全部版本范围与另一个资产的指定版本范围互不串用")
    void batchScopesDoNotBleed() throws Exception {
        insert("a1", "a", "1.0.0", "APPROVED", "success", 1);
        insert("a2", "a", "2.0.0", "APPROVED", "success", 2);
        insert("b1", "b", "1.0.0", "APPROVED", "success", 1);
        insert("b2", "b", "2.0.0", "APPROVED", "success", 2);
        assertThat(available(List.of(new AssetVersionScope("a", true, Set.of()), new AssetVersionScope("b", false, Set.of("b1")))))
                .extracting(MarketAssetVersions::getVersionId).containsExactlyInAnyOrder("a2", "b1");
    }

    @Test @DisplayName("管理查询可返回最新待审版本，但对外查询仍保持旧有效版本")
    void managementTargetIsSeparate() throws Exception {
        insert("old", "a", "1.0.0", "APPROVED", "success", 1);
        insert("pending", "a", "2.0.0", "PENDING", "pending", 2);
        var scopes = List.of(new AssetVersionScope("a", true, Set.of()));
        assertThat(service.findLatestForManagement(List.of("a")))
                .extracting(MarketAssetVersions::getVersionId).containsExactly("pending");
        assertThat(available(scopes)).extracting(MarketAssetVersions::getVersionId).containsExactly("old");
    }
}
