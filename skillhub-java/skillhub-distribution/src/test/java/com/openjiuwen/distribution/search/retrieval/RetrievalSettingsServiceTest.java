package com.openjiuwen.distribution.search.retrieval;

import com.openjiuwen.distribution.search.SearchTestData;
import com.openjiuwen.common.data.entity.SiteConfig;
import com.openjiuwen.common.data.service.SiteConfigService;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 数据库优先级和30秒缓存，模拟时钟不阻塞测试。 */
class RetrievalSettingsServiceTest {
    @Test @DisplayName("数据库覆盖默认配置，30秒内不重复查询，过期后加载新值")
    void refreshesAfterThirtySeconds() {
        var table = mock(SiteConfigService.class); var clock = new AtomicLong();
        given(table.listByIds(anyCollection())).willReturn(List.of(SiteConfig.builder().configKey("retrieval_rrf_k").configValue("70").build(),
                SiteConfig.builder().configKey("retrieval_rrf_bm25_weight").configValue("0.8").build()), List.of());
        var settings = new RetrievalSettingsService(table, SearchTestData.properties(), SearchTestData.mapper(), clock::get);
        assertThat(settings.current()).isEqualTo(new RetrievalSettingsService.Settings(70, .8));
        clock.set(Duration.ofSeconds(29).toNanos()); assertThat(settings.current().k()).isEqualTo(70); then(table).should(times(1)).listByIds(anyCollection());
        clock.set(Duration.ofSeconds(31).toNanos()); assertThat(settings.current()).isEqualTo(new RetrievalSettingsService.Settings(60, .5));
    }
    @Test @DisplayName("非法或空站点值逐字段回退，数据库短暂故障保留上次有效值")
    void fallsBackOnInvalidValuesOrDatabaseFailure() {
        var table = mock(SiteConfigService.class); var clock = new AtomicLong(); var props = SearchTestData.properties(); props.setBm25Weight(.3);
        given(table.listByIds(anyCollection())).willReturn(List.of(SiteConfig.builder().configKey("retrieval_rrf_k").configValue("70").build(),
                SiteConfig.builder().configKey("retrieval_rrf_bm25_weight").configValue(null).build()));
        var settings = new RetrievalSettingsService(table, props, SearchTestData.mapper(), clock::get);
        assertThat(settings.current()).isEqualTo(new RetrievalSettingsService.Settings(70, .3));
        clock.set(Duration.ofSeconds(31).toNanos()); given(table.listByIds(anyCollection())).willThrow(new org.springframework.dao.DataAccessResourceFailureException("down"));
        assertThat(settings.current()).isEqualTo(new RetrievalSettingsService.Settings(70, .3));
    }
}
