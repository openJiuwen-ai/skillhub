package com.openjiuwen.common.mybatis;

import com.openjiuwen.common.log.SensitiveMasker;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 慢 SQL 日志拦截器。
 *
 * <p>统计 Mapper 执行的 SQL 耗时，超过阈值时以 WARN 级别输出慢 SQL 日志，
 * 日志携带 traceId，参数经 {@link SensitiveMasker#maskText(String)} 脱敏并截断。
 * 阈值通过 {@code skillhub.sql.slow-threshold-ms} 配置，默认 1000 毫秒。
 */
@Component
@Intercepts({
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
        @Signature(type = Executor.class, method = "update",
                args = {MappedStatement.class, Object.class})
})
public class SlowSqlInterceptor implements Interceptor {

    private static final Logger log = LoggerFactory.getLogger(SlowSqlInterceptor.class);

    /** 日志中 SQL 与参数的最大长度 */
    private static final int MAX_LOG_LENGTH = 1000;

    /** 慢 SQL 阈值（毫秒） */
    private final long slowThresholdMs;

    /**
     * 构造慢 SQL 拦截器。
     *
     * @param slowThresholdMs 慢 SQL 阈值（毫秒）
     */
    public SlowSqlInterceptor(@Value("${skillhub.sql.slow-threshold-ms:1000}") long slowThresholdMs) {
        if (slowThresholdMs < 0) {
            throw new IllegalArgumentException("skillhub.sql.slow-threshold-ms 不能为负数");
        }
        this.slowThresholdMs = slowThresholdMs;
    }

    /**
     * 拦截 MyBatis 查询与更新执行，统计耗时并对慢 SQL 记录告警日志。
     *
     * @param invocation MyBatis 调用信息
     * @return 原执行结果
     * @throws Throwable 原方法异常
     */
    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        long startNanos = System.nanoTime();
        try {
            return invocation.proceed();
        } finally {
            long costMs = (System.nanoTime() - startNanos) / 1_000_000L;
            if (costMs >= slowThresholdMs) {
                logSlowSql(invocation, costMs);
            }
        }
    }

    /**
     * 输出慢 SQL 日志，参数经脱敏并截断。
     *
     * @param invocation 调用信息
     * @param costMs     执行耗时（毫秒）
     */
    private void logSlowSql(Invocation invocation, long costMs) {
        Object[] args = invocation.getArgs();
        String statementId = "-";
        String sql = "-";
        String params = "-";
        try {
            if (args.length > 0 && args[0] instanceof MappedStatement statement) {
                statementId = statement.getId();
                Object parameterObject = args.length > 1 ? args[1] : null;
                BoundSql boundSql = statement.getBoundSql(parameterObject);
                sql = boundSql.getSql();
                params = parameterObject == null ? "null" : String.valueOf(parameterObject);
            }
        } catch (RuntimeException ex) {
            sql = "<unavailable>";
        }
        log.warn("[SLOW-SQL] cost={}ms statement={} sql={} params={}",
                costMs, statementId, truncate(normalize(sql)), truncate(SensitiveMasker.maskText(params)));
    }

    /**
     * 压缩 SQL 中的连续空白，便于单行日志输出。
     *
     * @param sql 原始 SQL
     * @return 规范化后的 SQL
     */
    private String normalize(String sql) {
        return sql == null ? "-" : sql.replaceAll("\\s+", " ").trim();
    }

    /**
     * 截断过长日志文本。
     *
     * @param text 原始文本
     * @return 截断后的文本
     */
    private String truncate(String text) {
        if (text == null) {
            return "null";
        }
        return text.length() <= MAX_LOG_LENGTH ? text : text.substring(0, MAX_LOG_LENGTH) + "...";
    }
}
