package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.core.*;
import com.openjiuwen.marketplace.mapper.MarketAssetFilesMapper;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 使用生产Mapper XML和MyBatis-Plus查询验证版本隔离、稳定排序与参数绑定。 */
class MarketAssetFilesQueryTest {
    private SqlSession session;
    private MarketAssetFilesServiceImpl service;

    /** 每项测试独立内存库，不依赖已有业务数据。 */
    @BeforeEach void setup() throws Exception {
        var data = new JdbcDataSource(); data.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("test", new JdbcTransactionFactory(), data));
        String resource = "mapper/MarketAssetFilesMapper.xml";
        try(var input = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream(resource))) {
            new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession(true);
        service = new MarketAssetFilesServiceImpl();
        ReflectionTestUtils.setField(service, "baseMapper", session.getMapper(MarketAssetFilesMapper.class));
        try(var statement = session.getConnection().createStatement()) {
            statement.execute("""
                    CREATE TABLE market_asset_files (
                        file_id VARCHAR(50) PRIMARY KEY, version_id VARCHAR(50), path VARCHAR(512), file_size VARCHAR(255),
                        file_sha256 VARCHAR(64), content_type VARCHAR(128), is_icon INT, create_time TIMESTAMP,
                        UNIQUE(version_id, path)
                    )
                    """);
        }
    }

    /** 关闭会话并释放本项测试内存库。 */
    @AfterEach void close() { if(session != null) session.close(); }

    /** 参数化插入用于验证真实查询语义。 */
    private void insert(String id, String version, String path) throws Exception {
        try(var statement = session.getConnection().prepareStatement(
                "INSERT INTO market_asset_files(file_id,version_id,path,file_size,is_icon) VALUES(?,?,?,'12',0)")) {
            statement.setString(1,id); statement.setString(2,version); statement.setString(3,path); statement.executeUpdate();
        }
    }

    @Test void isolatesVersionsAndOrdersAllFilesByPath() throws Exception {
        insert("f3", "v1", "z.txt"); insert("f1", "v1", "a.md"); insert("f2", "v1", "demo/SKILL.md");
        insert("f4", "v2", "private.txt");
        assertThat(service.findByVersion("v1")).extracting(file -> file.getPath()).containsExactly("a.md", "demo/SKILL.md", "z.txt");
        assertThat(service.findByVersion("missing")).isEmpty();
    }

    @Test void versionValueIsBoundAsLiteralRatherThanSql() throws Exception {
        insert("f1", "v1", "file.txt");
        assertThat(service.findByVersion("v1' OR 1=1 --")).isEmpty();
        assertThat(service.findByVersion("v1")).hasSize(1);
    }
}
