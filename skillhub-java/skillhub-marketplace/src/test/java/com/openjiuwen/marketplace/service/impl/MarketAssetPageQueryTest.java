package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.*;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.marketplace.market.MarketAssetQuery;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.mapper.MarketAssetsMapper;
import com.openjiuwen.common.enums.AssetType;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 真实生产XML及分页拦截器：验证筛选先于COUNT/LIMIT，使用独立H2库不改动用户数据。 */
class MarketAssetPageQueryTest {
    private SqlSession session;
    private MarketAssetsServiceImpl service;

    /** 每项隔离数据；保持SELECT需要的完整资产列及版本存在性条件。 */
    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource(); source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var config = new MybatisConfiguration(); config.setEnvironment(new Environment("test", new JdbcTransactionFactory(), source));
        var pagination = new MybatisPlusInterceptor(); pagination.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL)); config.addInterceptor(pagination);
        String resource = "mapper/MarketAssetsMapper.xml";
        try (var input = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream(resource))) {
            new XMLMapperBuilder(input, config, resource, config.getSqlFragments()).parse();
        }
        session = new MybatisSqlSessionFactoryBuilder().build(config).openSession(true); service = new MarketAssetsServiceImpl();
        ReflectionTestUtils.setField(service, "baseMapper", session.getMapper(MarketAssetsMapper.class));
        try (var sql = session.getConnection().createStatement()) {
            sql.execute("CREATE TABLE market_assets(asset_id VARCHAR(50) PRIMARY KEY, asset_type VARCHAR(32), storage_mode VARCHAR(16), git_source_id VARCHAR(50), name VARCHAR(200), display_name VARCHAR(200), description VARCHAR(500), publisher_id VARCHAR(50), category_id VARCHAR(50), tags VARCHAR(1000), visibility VARCHAR(16), lifecycle VARCHAR(16), create_time TIMESTAMP, update_by VARCHAR(50), update_time TIMESTAMP)");
            sql.execute("CREATE TABLE market_asset_versions(version_id VARCHAR(50) PRIMARY KEY, asset_id VARCHAR(50), moderation_status VARCHAR(16), publish_result VARCHAR(16))");
            sql.execute("CREATE TABLE users(user_id VARCHAR(50) PRIMARY KEY, name VARCHAR(128), login VARCHAR(128))");
        }
    }

    /** 内存库最后连接关闭即释放。 */
    @AfterEach void close() { if (session != null) session.close(); }

    /** 绑定测试值，不依赖自动ID或公共连接配置。 */
    private void insert(String id, String type, String tags, String visibility, String lifecycle, String status, String publish) throws Exception {
        try (var sql = session.getConnection().prepareStatement("INSERT INTO market_assets(asset_id,asset_type,name,display_name,description,category_id,tags,visibility,lifecycle,update_time) VALUES(?,?,?,?,?,?,?,?,?,TIMESTAMP '2026-12-19 00:00:00')")) {
            sql.setString(1,id); sql.setString(2,type); sql.setString(3,id); sql.setString(4,id); sql.setString(5,"description");
            sql.setString(6,"c1"); sql.setString(7,tags); sql.setString(8,visibility); sql.setString(9,lifecycle); sql.executeUpdate();
        }
        try (var sql = session.getConnection().prepareStatement("INSERT INTO market_asset_versions VALUES(?,?,?,?)")) {
            sql.setString(1,"v_"+id); sql.setString(2,id); sql.setString(3,status); sql.setString(4,publish); sql.executeUpdate();
        }
    }

    /** 名称与登录名分别绑定，确保筛选字段采用响应中的显示名而非登录名。 */
    private void publisher(String id, String name, String login) throws Exception {
        try (var sql = session.getConnection().prepareStatement("INSERT INTO users(user_id,name,login) VALUES(?,?,?)")) {
            sql.setString(1, id); sql.setString(2, name); sql.setString(3, login); sql.executeUpdate();
        }
    }

    /** 为既有测试资产补充发布者，绑定值不参与SQL拼接。 */
    private void ownership(String assetId, String publisherId) throws Exception {
        try (var sql = session.getConnection().prepareStatement("UPDATE market_assets SET publisher_id=? WHERE asset_id=?")) {
            sql.setString(1, publisherId); sql.setString(2, assetId); sql.executeUpdate();
        }
    }

    /** 同名作者全部匹配，但不扩大公开、生命周期或审核范围；COUNT先于分页且不因多版本重复。 */
    @Test void publisherNameFiltersBeforeCountAndPaginationWithoutExpandingVisibility() throws Exception {
        publisher("u1", "作者", "first-login"); publisher("u2", "作者", "second-login");
        publisher("u3", "作者Plus", "third-login"); publisher("u4", "其他作者", "作者");
        insert("a1", "skill", "SQL", "public", "published", "APPROVED", "success"); ownership("a1", "u1");
        insert("a2", "skill", "SQL", "public", "published", "APPROVED", "success"); ownership("a2", "u2");
        insert("partial", "skill", "SQL", "public", "published", "APPROVED", "success"); ownership("partial", "u3");
        insert("login", "skill", "SQL", "public", "published", "APPROVED", "success"); ownership("login", "u4");
        insert("private", "skill", "SQL", "private", "published", "APPROVED", "success"); ownership("private", "u1");
        insert("offline", "skill", "SQL", "public", "offline", "APPROVED", "success"); ownership("offline", "u1");
        insert("pending", "skill", "SQL", "public", "published", "PENDING", "pending"); ownership("pending", "u1");
        try (var sql = session.getConnection().createStatement()) {
            sql.execute("INSERT INTO market_asset_versions VALUES('second-version','a1','APPROVED','success')");
        }
        var query = new MarketAssetQuery(); query.setPublisherName(" 作者 ");
        var page = service.findMarketPage(new Page<>(1, 1), query.criteria(true));
        assertThat(page.getTotal()).isEqualTo(2); assertThat(page.getRecords()).extracting(MarketAssets::getAssetId).containsExactly("a1");
        assertThat(service.findMarketPage(new Page<>(2, 1), query.criteria(true)).getRecords())
                .extracting(MarketAssets::getAssetId).containsExactly("a2");
        page = service.findMarketPage(new Page<>(3, 1), query.criteria(true));
        assertThat(page.getRecords()).isEmpty(); assertThat(page.getTotal()).isEqualTo(2);
    }

    /** 显示名包含通配符或SQL片段时仍是字面值，空白/不传不增加筛选，不存在的名称返回空。 */
    @Test void publisherNamesAreBoundLiterallyAndBlankMeansNoFilter() throws Exception {
        publisher("u1", "100%_作者!", "one"); publisher("u2", "100XX作者!", "two");
        publisher("u3", "' OR 1=1 --", "three");
        for (int index = 1; index <= 3; index++) {
            insert("a" + index, "skill", "SQL", "public", "published", "APPROVED", "success");
            ownership("a" + index, "u" + index);
        }
        var query = new MarketAssetQuery(); query.setPublisherName("100%_作者!");
        assertThat(service.findMarketPage(new Page<>(1, 10), query.criteria(true)).getRecords())
                .extracting(MarketAssets::getAssetId).containsExactly("a1");
        query.setPublisherName("' OR 1=1 --");
        assertThat(service.findMarketPage(new Page<>(1, 10), query.criteria(true)).getRecords())
                .extracting(MarketAssets::getAssetId).containsExactly("a3");
        query.setPublisherName("missing"); assertThat(service.findMarketPage(new Page<>(1, 10), query.criteria(true)).getTotal()).isZero();
        query.setPublisherName(" \t "); assertThat(service.findMarketPage(new Page<>(1, 10), query.criteria(true)).getTotal()).isEqualTo(3);
        query.setPublisherName(null); assertThat(service.findMarketPage(new Page<>(1, 10), query.criteria(true)).getTotal()).isEqualTo(3);
    }

    /** 普通/SQL降级和检索回表共用名称条件，兼容标签、分类和类型，不用LIKE误过滤语义召回。 */
    @Test void publisherFilterAppliesToDatabaseAndCandidatesWithOtherCriteria() throws Exception {
        publisher("u1", "作者", "one"); publisher("u2", "其他作者", "two");
        insert("a-sql", "skill", "SQL", "public", "published", "APPROVED", "success"); ownership("a-sql", "u1");
        insert("a-java", "skill", "Java", "public", "published", "APPROVED", "success"); ownership("a-java", "u1");
        insert("b-sql", "skill", "SQL", "public", "published", "APPROVED", "success"); ownership("b-sql", "u2");
        insert("a-mcp", "agent-mcp", "SQL", "public", "published", "APPROVED", "success"); ownership("a-mcp", "u1");
        var query = new MarketAssetQuery(); query.setPublisherName("作者"); query.setAssetType(AssetType.SKILL);
        query.setCategoryId("c1"); query.setTags(List.of("SQL")); query.setKeyword("description");
        assertThat(service.findMarketPage(new Page<>(1, 10), query.criteria(true)).getRecords())
                .extracting(MarketAssets::getAssetId).containsExactly("a-sql");
        query.setKeyword("同义词");
        assertThat(service.findMarketCandidates(query.criteria(false), List.of("b-sql", "a-java", "a-sql", "a-mcp")))
                .extracting(MarketAssets::getAssetId).containsExactly("a-sql");
        assertThat(service.findMarketPage(new Page<>(1, 10), query.criteria(true)).getTotal()).isZero();
        query.setPublisherName("missing");
        assertThat(service.findMarketCandidates(query.criteria(false), List.of("a-sql"))).isEmpty();
    }

    /** 常规完整分页不能复用只返回Top50的检索候选SQL。 */
    @Test void pagesBeyondFiftyWithAccurateCount() throws Exception {
        for (int i=0;i<65;i++) insert(String.format("a%03d",i),"skill","SQL","public","published","APPROVED","success");
        try (var sql=session.getConnection().createStatement()) {
            sql.execute("INSERT INTO market_asset_versions VALUES('another','a000','APPROVED','success'),('pending','a001','PENDING','pending')");
        }
        var page=service.findMarketPage(new Page<>(6,10),new MarketAssetQuery().criteria(true));
        assertThat(page.getTotal()).isEqualTo(65); assertThat(page.getRecords()).hasSize(10).extracting(MarketAssets::getAssetId).startsWith("a050").endsWith("a059");
        assertThat(service.findMarketPage(new Page<>(7,10),new MarketAssetQuery().criteria(true)).getRecords()).hasSize(5);
        assertThat(service.findMarketPage(new Page<>(8,10),new MarketAssetQuery().criteria(true)).getRecords()).isEmpty();
    }

    /** 资产与版本两层状态共同限制市场，而最新待审版本不遮盖已有有效版本。 */
    @Test void filtersPublicPublishedApprovedBeforePagination() throws Exception {
        insert("valid","skill","SQL","public","published","APPROVED","success");
        insert("private","skill","SQL","private","published","APPROVED","success");
        insert("draft","skill","SQL","public","draft","APPROVED","success");
        insert("offline","skill","SQL","public","offline","APPROVED","success");
        insert("deprecated","skill","SQL","public","deprecated","APPROVED","success");
        insert("pending","skill","SQL","public","published","PENDING","success");
        insert("version_offline","skill","SQL","public","published","APPROVED","offline");
        insert("unknown","unknown","SQL","public","published","APPROVED","success");
        var page=service.findMarketPage(new Page<>(1,10),new MarketAssetQuery().criteria(true));
        assertThat(page.getTotal()).isEqualTo(1); assertThat(page.getRecords()).extracting(MarketAssets::getAssetId).containsExactly("valid");
    }

    /** 多标签AND、中文分隔及正则元字符都按完整字面标签处理。 */
    @Test void exactTagsAndScalarFilters() throws Exception {
        insert("exact","skill"," C++ ， SQL, [x], a\\Eb ","public","published","APPROVED","success");
        insert("partial","skill","C++,SQLPlus,[x],a\\Eb","public","published","APPROVED","success");
        insert("case","skill","C++,sql,[x],a\\Eb","public","published","APPROVED","success");
        insert("type","agent-mcp","C++,SQL,[x],a\\Eb","public","published","APPROVED","success");
        var query=new MarketAssetQuery(); query.setCategoryId("c1"); query.setAssetType(AssetType.SKILL); query.setTags(List.of("C++","SQL","[x]","a\\Eb"));
        assertThat(service.findMarketPage(new Page<>(1,10),query.criteria(true)).getRecords()).extracting(MarketAssets::getAssetId).containsExactly("exact");
        query.setCategoryId("' OR 1=1 --"); assertThat(service.findMarketPage(new Page<>(1,10),query.criteria(true)).getTotal()).isZero();
    }

    /** LIKE只在数据库模式使用，所有通配符及引号保持字面意义。 */
    @Test void literalKeywordAndCandidateFiltering() throws Exception {
        insert("100%_SQL!","skill","SQL","public","published","APPROVED","success");
        insert("100XXSQL!","skill","SQL","public","published","APPROVED","success");
        var query=new MarketAssetQuery(); query.setKeyword("100%_SQL!");
        assertThat(service.findMarketPage(new Page<>(1,10),query.criteria(true)).getRecords()).extracting(MarketAssets::getAssetId).containsExactly("100%_SQL!");
        query.setKeyword("synonym");
        assertThat(service.findMarketCandidates(query.criteria(false),List.of("100%_SQL!"))).hasSize(1);
        assertThat(service.findMarketPage(new Page<>(1,10),query.criteria(true)).getTotal()).isZero();
        query.setKeyword("' OR 1=1 --"); assertThat(service.findMarketPage(new Page<>(1,10),query.criteria(true)).getTotal()).isZero();
        assertThat(service.findMarketCandidates(query.criteria(false),List.of())).isEmpty();
    }
}
