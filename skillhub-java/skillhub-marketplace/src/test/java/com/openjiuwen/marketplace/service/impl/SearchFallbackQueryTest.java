package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.mapper.MarketAssetsMapper;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.LocalDateTime;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** H2 MySQL模式执行生产XML，验证降级候选的状态过滤顺序和普通文本绑定。 */
class SearchFallbackQueryTest {
    private SqlSession session;
    private MarketAssetsServiceImpl service;
    /** 每项创建独立内存库，不读取用户现有业务数据。 */
    @BeforeEach void setup() throws Exception {
        var dataSource = new JdbcDataSource(); dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var configuration = new MybatisConfiguration(); configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), dataSource));
        String resource = "mapper/MarketAssetsMapper.xml";
        try (var input = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream(resource))) {
            new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession(true); service = new MarketAssetsServiceImpl();
        ReflectionTestUtils.setField(service, "baseMapper", session.getMapper(MarketAssetsMapper.class));
        try (var statement = session.getConnection().createStatement()) {
            statement.execute("CREATE TABLE market_assets(asset_id VARCHAR(50) PRIMARY KEY, name VARCHAR(200), display_name VARCHAR(200), description VARCHAR(500), tags VARCHAR(200), asset_type VARCHAR(32), visibility VARCHAR(16), category_id VARCHAR(50), lifecycle VARCHAR(16), update_time TIMESTAMP)");
            statement.execute("CREATE TABLE market_asset_versions(version_id VARCHAR(50) PRIMARY KEY, asset_id VARCHAR(50), moderation_status VARCHAR(16), publish_result VARCHAR(16))");
        }
    }
    /** 关闭最后一个连接后内存数据库自动释放。 */
    @AfterEach void close() { if (session != null) session.close(); }
    /** 仅插入用例字段，避免依赖生产ID生成及自动填充。 */
    private void insert(String id, String name, String type, String visibility, String lifecycle, String status, String result, int age) throws Exception {
        try (var statement = session.getConnection().prepareStatement("INSERT INTO market_assets VALUES (?,?,?,?,?,?,?,?,?,?)")) {
            statement.setString(1, id); statement.setString(2, name); statement.setString(3, name); statement.setString(4, "description");
            statement.setString(5, "tags"); statement.setString(6, type); statement.setString(7, visibility); statement.setString(8, "c1");
            statement.setString(9, lifecycle); statement.setObject(10, LocalDateTime.of(2026, 1, 1, 0, 0).plusSeconds(age)); statement.executeUpdate();
        }
        try (var statement = session.getConnection().prepareStatement("INSERT INTO market_asset_versions VALUES (?,?,?,?)")) {
            statement.setString(1, "v_" + id); statement.setString(2, id); statement.setString(3, status); statement.setString(4, result); statement.executeUpdate();
        }
    }
    @Test @DisplayName("60个较新待审资产不能挤占LIMIT，旧有效资产仍被召回")
    void filtersVersionStatusBeforeLimit() throws Exception {
        insert("valid", "SQL", "skill", "public", "published", "APPROVED", "success", 0);
        for (int i = 0; i < 60; i++) insert("pending" + i, "SQL", "skill", "public", "published", "PENDING", "pending", i + 1);
        insert("offline", "SQL", "skill", "public", "published", "APPROVED", "offline", 100);
        insert("asset_offline", "SQL", "skill", "public", "offline", "APPROVED", "success", 101);
        assertThat(service.findSearchFallbackCandidates("SQL", null, "public", null)).extracting(MarketAssets::getAssetId).containsExactly("valid");
    }

    @Test @DisplayName("索引源按主键游标分批，不排除下架资产、不受输入SQL片段影响")
    void scansIndexIdsByCursor() throws Exception {
        for (int i = 0; i < 105; i++) insert(String.format("a%03d", i), "SQL", "skill", "public", "offline", "APPROVED", "offline", i);
        var first = service.findIndexAssetIds(null); assertThat(first).hasSize(100).startsWith("a000").endsWith("a099");
        assertThat(service.findIndexAssetIds("a099")).containsExactly("a100", "a101", "a102", "a103", "a104");
        assertThat(service.findIndexAssetIds("z' OR '1'='1")).isEmpty();
    }
    @Test @DisplayName("百分号、下划线、ESCAPE符及引号作为普通文本，不改变SQL结构")
    void bindsAndEscapesLiteralText() throws Exception {
        insert("literal", "100%_SQL!", "skill", "public", "published", "APPROVED", "success", 0);
        insert("wildcard", "100XXSQL!", "skill", "public", "published", "APPROVED", "success", 1);
        assertThat(service.findSearchFallbackCandidates("100%_SQL!", null, null, null)).extracting(MarketAssets::getAssetId).containsExactly("literal");
        assertThat(service.findSearchFallbackCandidates("' OR 1=1 --", null, null, null)).isEmpty();
    }
    @Test @DisplayName("类型、可见性和分类过滤在数据库候选阶段生效")
    void appliesScalarFilters() throws Exception {
        insert("public_skill", "SQL", "skill", "public", "published", "APPROVED", "success", 0);
        insert("private_skill", "SQL", "skill", "private", "published", "APPROVED", "success", 0);
        insert("public_agent", "SQL", "agent-mcp", "public", "published", "APPROVED", "success", 0);
        assertThat(service.findSearchFallbackCandidates("SQL", "skill", "public", "c1")).extracting(MarketAssets::getAssetId).containsExactly("public_skill");
        assertThat(service.findSearchFallbackCandidates("SQL", "skill", "public", "missing")).isEmpty();
    }
}
