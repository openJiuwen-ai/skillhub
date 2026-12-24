package com.openjiuwen.distribution.download;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.mybatis.MybatisPlusConfig;
import com.openjiuwen.distribution.mapper.DownloadEventsMapper;
import com.openjiuwen.distribution.service.DownloadEventsService;
import com.openjiuwen.distribution.service.impl.DownloadEventsServiceImpl;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 生产DDL、Mapper和公共分页插件在独立H2中执行，不访问开发数据库或对象存储。 */
class DownloadEventsPageTest {
    private JdbcTemplate sql;
    private DownloadEventsService service;

    /** 只创建流水表，确保全表总数不依赖资产存在、发布状态或其他业务表。 */
    @BeforeEach
    void setup() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        sql = new JdbcTemplate(source);
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("db/init-ddl.sql"))) root = root.getParent();
        String ddl = Files.readString(Objects.requireNonNull(root).resolve("db/init-ddl.sql"));
        var table = Pattern.compile("CREATE TABLE `download_events` \\(.*?\\) ENGINE=.*?;", Pattern.DOTALL).matcher(ddl);
        assertThat(table.find()).isTrue();
        sql.execute(table.group());

        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        factory.setConfiguration(new MybatisConfiguration());
        factory.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        factory.setMapperLocations(new ClassPathResource("mapper/DownloadEventsMapper.xml"));
        var sessions = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        var target = new DownloadEventsServiceImpl();
        ReflectionTestUtils.setField(target, "baseMapper", sessions.getMapper(DownloadEventsMapper.class));
        // 使用真实事务代理，让服务方法的只读事务参与分页COUNT及记录读取。
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(source),
                new AnnotationTransactionAttributeSource()));
        service = (DownloadEventsService) proxy.getProxy();
    }

    /** 释放每个用例独立的内存库，测试流水不落开发库。 */
    @AfterEach
    void close() {
        if (sql != null) sql.execute("SHUTDOWN");
    }

    /** 同一个用户、资产、版本可写多条流水，身份和IP只用于验证不被接口返回。 */
    private void add(String id, String asset, String source, int minute) {
        sql.update("INSERT INTO download_events(download_event_id,asset_id,version_id,consumer_type,consumer_id,source,ip,create_time) VALUES(?,?,?,?,?,?,?,?)",
                id, asset, "v1", "user", "private-user", source, "192.0.2.1",
                LocalDateTime.of(2026, 12, 23, 10, 0).plusMinutes(minute));
    }

    /** 空表默认分页回执完整，total采用数值零。 */
    @Test
    void emptyTableKeepsDefaultPagination() {
        var result = service.queryPage(new DownloadEventQuery());
        assertThat(result.getRecords()).isEmpty();
        assertThat(result.getTotal()).isZero();
        assertThat(result.getPageNum()).isEqualTo(1);
        assertThat(result.getPageSize()).isEqualTo(10);
        assertThat(result.getPages()).isZero();
    }

    /** 全局COUNT包含重复请求、不同来源、不同资产和已无资产记录的流水。 */
    @Test
    void totalsAllRetainedRequestsAndKeepsTotalBeyondLastPage() {
        add("d1", "a", "web", 0); add("d2", "a", "web", 1);
        add("d3", "a", "api", 2); add("d4", "deleted-asset", "cli", 3);
        var query = new DownloadEventQuery(); query.setPageSize(2L);
        assertThat(service.queryPage(query).getTotal()).isEqualTo(4);
        query.setPageNum(2L);
        assertThat(service.queryPage(query).getRecords()).extracting(DownloadEventItem::downloadEventId)
                .containsExactly("d2", "d1");
        query.setPageNum(3L);
        var page = service.queryPage(query);
        assertThat(page.getTotal()).isEqualTo(4);
        assertThat(page.getPages()).isEqualTo(2);
        assertThat(page.getPageNum()).isEqualTo(3);
        assertThat(page.getRecords()).isEmpty();
        // 没有缓存总数；新保留流水在后续请求中参与COUNT。
        add("d5", "b", "api", 4);
        assertThat(service.queryPage(query).getTotal()).isEqualTo(5);
    }

    /** 时间倒序及ID倒序构成稳定顺序，避免同时间记录在不同页重复。 */
    @Test
    void ordersByTimeThenIdAcrossPages() {
        add("d1", "a", "web", 1); add("d2", "a", "api", 1); add("d3", "a", "cli", 0);
        var query = new DownloadEventQuery(); query.setPageSize(1L);
        assertThat(service.queryPage(query).getRecords()).extracting(DownloadEventItem::downloadEventId).containsExactly("d2");
        query.setPageNum(2L);
        assertThat(service.queryPage(query).getRecords()).extracting(DownloadEventItem::downloadEventId).containsExactly("d1");
        query.setPageNum(3L);
        assertThat(service.queryPage(query).getRecords()).extracting(DownloadEventItem::downloadEventId).containsExactly("d3");
    }

    /** 分页非正值沿用公共默认，超大条数归一化至公共上限而非读取全库明细。 */
    @Test
    void normalizesPaginationAndCapsPageSize() {
        for (int index = 0; index < 105; index++) add(String.format("d%03d", index), "a", "web", index);
        var query = new DownloadEventQuery(); query.setPageNum(0L); query.setPageSize(-1L);
        var page = service.queryPage(query);
        assertThat(page.getPageNum()).isEqualTo(1); assertThat(page.getRecords()).hasSize(10);
        query.setPageSize(1000L); page = service.queryPage(query);
        assertThat(page.getTotal()).isEqualTo(105); assertThat(page.getRecords()).hasSize(100);
        assertThat(page.getPageSize()).isEqualTo(100); assertThat(page.getPages()).isEqualTo(2);
    }

    /** 极大页码溢出明确返回参数错误，不将溢出交给数据库执行。 */
    @Test
    void rejectsOverflowBeforeDatabaseQuery() {
        var query = new DownloadEventQuery(); query.setPageNum(Long.MAX_VALUE);
        sql.execute("DROP TABLE download_events");
        assertThatThrownBy(() -> service.queryPage(query)).isInstanceOf(BizException.class)
                .hasMessage("分页偏移超过支持范围");
    }

    /** COUNT查询失败必须向上抛出，不能伪装为无下载记录。 */
    @Test
    void doesNotTurnDatabaseFailureIntoZero() {
        sql.execute("DROP TABLE download_events");
        assertThatThrownBy(() -> service.queryPage(new DownloadEventQuery())).isInstanceOf(DataAccessException.class);
    }
}
