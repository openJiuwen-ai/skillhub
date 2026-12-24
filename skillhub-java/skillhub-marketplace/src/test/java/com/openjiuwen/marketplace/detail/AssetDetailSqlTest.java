package com.openjiuwen.marketplace.detail;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.*;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.marketplace.mapper.AssetDetailStatisticsMapper;
import com.openjiuwen.marketplace.service.impl.MarketAssetVersionsServiceImpl;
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
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 隔离H2执行生产XML及分页插件，验证授权范围、状态、稳定排序、COUNT和独立聚合。 */
class AssetDetailSqlTest {
    private SqlSession session;
    private MarketAssetVersionsServiceImpl versions;

    /** 临时数据库不读取用户现有业务数据。 */
    @BeforeEach void setup() throws Exception {
        var source=new JdbcDataSource(); source.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL");
        var config=new MybatisConfiguration(); config.setEnvironment(new Environment("test",new JdbcTransactionFactory(),source));
        var interceptor=new MybatisPlusInterceptor(); interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL)); config.addInterceptor(interceptor);
        for(String resource:List.of("mapper/MarketAssetVersionsMapper.xml","mapper/AssetDetailStatisticsMapper.xml")) {
            try(var input=Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream(resource))) {
                new XMLMapperBuilder(input,config,resource,config.getSqlFragments()).parse();
            }
        }
        session=new MybatisSqlSessionFactoryBuilder().build(config).openSession(true); versions=new MarketAssetVersionsServiceImpl();
        ReflectionTestUtils.setField(versions,"baseMapper",session.getMapper(MarketAssetVersionsMapper.class));
        try(var sql=session.getConnection().createStatement()) {
            sql.execute("CREATE TABLE market_asset_versions(version_id VARCHAR(50) PRIMARY KEY,asset_id VARCHAR(50),version VARCHAR(50),changelog TEXT,file_path TEXT,file_size BIGINT,artifact_sha256 VARCHAR(64),moderation_status VARCHAR(16),publish_result VARCHAR(32),review_record_id VARCHAR(50),created_by VARCHAR(50),create_time TIMESTAMP,update_by VARCHAR(50),update_time TIMESTAMP)");
            sql.execute("CREATE TABLE market_asset_likes(asset_id VARCHAR(50),user_id VARCHAR(50))");
            sql.execute("CREATE TABLE market_asset_stars(asset_id VARCHAR(50),user_id VARCHAR(50))");
            sql.execute("CREATE TABLE market_reviews(asset_id VARCHAR(50),user_id VARCHAR(50),score INT)");
            sql.execute("CREATE TABLE view_events(asset_id VARCHAR(50))");
        }
    }
    /** 关闭最后连接释放内存库。 */
    @AfterEach void close() { if(session!=null) session.close(); }
    /** 固定相同创建时间以验证ID平局排序，参数全部绑定。 */
    private void insert(String id,String asset,String status,String result) throws Exception {
        try(var sql=session.getConnection().prepareStatement("INSERT INTO market_asset_versions(version_id,asset_id,version,moderation_status,publish_result,create_time) VALUES(?,?,'1.0.0',?,?,TIMESTAMP '2026-12-19 00:00:00')")) {
            sql.setString(1,id);sql.setString(2,asset);sql.setString(3,status);sql.setString(4,result);sql.executeUpdate();
        }
    }
    @Test @DisplayName("普通公开全版本授权范围仍排除待审等状态，COUNT正确且可翻过50条")
    void publicScopeDoesNotGrantManagementStates() throws Exception {
        for(int i=0;i<65;i++) insert(String.format("v%03d",i),"a","APPROVED","success");
        insert("new_pending","a","PENDING","pending"); insert("offline","a","APPROVED","offline"); insert("draft","a","DRAFT","pending");
        insert("other","b","APPROVED","success");
        var scope=new AssetVersionScope("a",true,Set.of());
        var page=versions.findVisiblePage(new Page<>(6,10),scope,false);
        assertThat(page.getTotal()).isEqualTo(65); assertThat(page.getRecords()).hasSize(10)
                .extracting(MarketAssetVersions::getVersionId).startsWith("v014").endsWith("v005");
        assertThat(versions.findVisiblePage(new Page<>(8,10),scope,false).getRecords()).isEmpty();
        assertThat(versions.findVisiblePage(new Page<>(1,100),scope,true).getTotal()).isEqualTo(68);
    }
    @Test @DisplayName("指定授权版本范围先于分页，空范围与伪SQL字符串不能扩大查询")
    void restrictedScopeAndInjectionStayBounded() throws Exception {
        insert("v1","a","APPROVED","success");insert("v2","a","APPROVED","success");insert("v3","a","PENDING","pending");
        var page=versions.findVisiblePage(new Page<>(1,10),new AssetVersionScope("a",false,Set.of("v1","v3")),false);
        assertThat(page.getTotal()).isEqualTo(1); assertThat(page.getRecords()).extracting(MarketAssetVersions::getVersionId).containsExactly("v1");
        assertThat(versions.findVisiblePage(new Page<>(1,10),new AssetVersionScope("a",false,Set.of()),false).getTotal()).isZero();
        assertThat(versions.findVisiblePage(new Page<>(1,10),new AssetVersionScope("' OR 1=1 --",true,Set.of()),false).getTotal()).isZero();
        assertThatThrownBy(()->versions.findVisiblePage(new Page<>(1,10),new AssetVersionScope("a",false,Set.of("v1")),true))
                .isInstanceOf(com.openjiuwen.common.error.BizException.class);
    }
    @Test @DisplayName("多个关系表独立聚合不重复放大，同一用户多条评价计入均分和条数")
    void independentStatisticsAndUserState() throws Exception {
        try(var sql=session.getConnection().createStatement()) {
            sql.execute("INSERT INTO market_asset_likes VALUES('a','u1'),('a','u2'),('b','u1')");
            sql.execute("INSERT INTO market_asset_stars VALUES('a','u2'),('a','u3'),('a','u4')");
            sql.execute("INSERT INTO market_reviews VALUES('a','u1',5),('a','u1',3),('b','u1',1)");
            sql.execute("INSERT INTO view_events VALUES('a'),('a'),('a'),('a'),('b')");
        }
        var mapper=session.getMapper(AssetDetailStatisticsMapper.class); var user=mapper.selectStatistics("a","u1");
        assertThat(user.getLikeCount()).isEqualTo(2);assertThat(user.getStarCount()).isEqualTo(3);
        assertThat(user.getReviewCount()).isEqualTo(2);assertThat(user.getAverageScore()).isEqualByComparingTo("4");
        assertThat(user.getViewCount()).isEqualTo(4);assertThat(user.isLiked()).isTrue();assertThat(user.isStarred()).isFalse();
        var anonymous=mapper.selectStatistics("a",null);assertThat(anonymous.isLiked()).isFalse();assertThat(anonymous.isStarred()).isFalse();
    }
    @Test @DisplayName("无互动数据仍返回零计数和空均分，而不是空对象或0星")
    void emptyStatisticsAreDefined() {
        var result=session.getMapper(AssetDetailStatisticsMapper.class).selectStatistics("empty",null);
        assertThat(result.getLikeCount()).isZero();assertThat(result.getReviewCount()).isZero();assertThat(result.getAverageScore()).isNull();
    }
}
