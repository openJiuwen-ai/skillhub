package com.openjiuwen.distribution.statistics;

import com.baomidou.mybatisplus.core.*;
import com.openjiuwen.distribution.mapper.DownloadEventsMapper;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.*;

/** 使用生产DDL及真实XML验证指定资产下载统计，只写独立内存库，不连接开发服务。 */
class AssetDownloadStatisticsTest {
    private SqlSession session;
    private DefaultAssetDownloadStatisticsReader reader;

    /** 为每个用例创建独立流水表，SQL仍加载归属模块实际Mapper。 */
    @BeforeEach void setup() throws Exception {
        var source = new JdbcDataSource(); source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
        var config = new MybatisConfiguration(); config.setEnvironment(new Environment("test", new JdbcTransactionFactory(), source));
        String resource = "mapper/DownloadEventsMapper.xml";
        try (var input = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream(resource))) {
            new XMLMapperBuilder(input, config, resource, config.getSqlFragments()).parse();
        }
        session = new MybatisSqlSessionFactoryBuilder().build(config).openSession(true);
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("db/init-ddl.sql"))) root = root.getParent();
        String ddl = Files.readString(Objects.requireNonNull(root).resolve("db/init-ddl.sql"));
        var table = Pattern.compile("CREATE TABLE `download_events` \\(.*?\\) ENGINE=.*?;", Pattern.DOTALL).matcher(ddl);
        assertThat(table.find()).isTrue();
        try (var sql = session.getConnection().createStatement()) { sql.execute(table.group()); }
        reader = new DefaultAssetDownloadStatisticsReader(session.getMapper(DownloadEventsMapper.class));
    }

    /** 关闭最后一个连接后内存数据库随之释放，不保留测试流水。 */
    @AfterEach void close() { if (session != null) session.close(); }

    /** 构造真实必填字段；同用户重复下载、不同版本和来源都使用独立流水ID。 */
    private void add(String id, String assetId, String versionId, String type, String user, String origin, LocalDateTime time) throws Exception {
        try (var insert = session.getConnection().prepareStatement(
                "INSERT INTO download_events(download_event_id,asset_id,version_id,consumer_type,consumer_id,source,create_time) VALUES(?,?,?,?,?,?,?)")) {
            insert.setString(1, id); insert.setString(2, assetId); insert.setString(3, versionId);
            insert.setString(4, type); insert.setString(5, user); insert.setString(6, origin); insert.setObject(7, time);
            insert.executeUpdate();
        }
    }

    /** 指定资产计数保持原口径，群组消费者ID相同也不冒充用户个人下载状态。 */
    @Test void countsRequestsAndOnlyTrustedUserHistory() throws Exception {
        var now = LocalDateTime.of(2026, 12, 23, 10, 0);
        add("d1", "a", "v1", "user", "u1", "web", now);
        add("d2", "a", "v1", "user", "u1", "web", now);
        add("d3", "a", "v1", "app", "u2", "api", now);
        add("d4", "a", "v1", "anonymous", null, "cli", now);
        add("d5", "b", "v2", "user", "u2", "web", now);
        var user = reader.read("a", "u1"); assertThat(user.requestCount()).isEqualTo(4); assertThat(user.downloadedByUser()).isTrue();
        assertThat(reader.read("a", "u2").downloadedByUser()).isFalse(); assertThat(reader.read("a", null).downloadedByUser()).isFalse();
        assertThat(reader.read("missing", null).requestCount()).isZero();
        assertThat(reader.read("' OR 1=1 --", null).requestCount()).isZero();
    }
}
