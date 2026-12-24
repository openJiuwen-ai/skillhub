package com.openjiuwen.distribution.search.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.common.data.service.SiteConfigService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;

/** 当前配置表是site_config，数据库值优先于环境绑定和代码默认，JVM内缓存30秒。 */
@Slf4j
@Service
public class RetrievalSettingsService {
    private final SiteConfigService config;
    private final SearchProperties properties;
    private final ObjectMapper mapper;
    private final LongSupplier clock;
    private volatile Settings cached;
    private volatile long expiresAt;
    /** 使用共享表级契约，只读配置，不依赖治理模块实现类。 */
    @org.springframework.beans.factory.annotation.Autowired
    public RetrievalSettingsService(SiteConfigService config, SearchProperties properties, ObjectMapper mapper) {
        this(config, properties, mapper, System::nanoTime);
    }
    /** 单调时钟可注入，测试缓存过期不需要阻塞睡眠。 */
    RetrievalSettingsService(SiteConfigService config, SearchProperties properties, ObjectMapper mapper, LongSupplier clock) {
        this.config = config; this.properties = properties; this.mapper = mapper; this.clock = clock;
    }
    /** 无效站点值按字段回退；配置读取故障保留上次值或环境默认，并在下一窗口重试。 */
    public Settings current() {
        if (cached != null && clock.getAsLong() < expiresAt) return cached;
        synchronized (this) {
            if (cached != null && clock.getAsLong() < expiresAt) return cached;
            int k = properties.getRrfK(); double weight = properties.getBm25Weight();
            try {
                for (var row : config.listByIds(List.of("retrieval_rrf_k", "retrieval_rrf_bm25_weight"))) {
                    try {
                        if (row.getConfigValue() == null) throw new IllegalArgumentException();
                        var value = mapper.readTree(row.getConfigValue());
                        if (value == null) throw new IllegalArgumentException();
                        if ("retrieval_rrf_k".equals(row.getConfigKey())) {
                            if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 1 || value.intValue() > 10000) throw new IllegalArgumentException();
                            k = value.intValue();
                        } else if ("retrieval_rrf_bm25_weight".equals(row.getConfigKey())) {
                            if (!value.isNumber() || !Double.isFinite(value.doubleValue()) || value.doubleValue() < 0 || value.doubleValue() > 1) throw new IllegalArgumentException();
                            weight = value.doubleValue();
                        }
                    } catch (java.io.IOException | IllegalArgumentException ex) { log.warn("invalid retrieval configuration key={}", row.getConfigKey()); }
                }
                cached = new Settings(k, weight);
            } catch (org.springframework.dao.DataAccessException ex) {
                log.warn("retrieval configuration unavailable type={}", ex.getClass().getSimpleName());
                if (cached == null) cached = new Settings(k, weight);
            }
            expiresAt = clock.getAsLong() + Duration.ofSeconds(30).toNanos(); return cached;
        }
    }
    /** 同一请求使用同一份融合参数快照。 */
    public record Settings(int k, double bm25Weight) { }
}
