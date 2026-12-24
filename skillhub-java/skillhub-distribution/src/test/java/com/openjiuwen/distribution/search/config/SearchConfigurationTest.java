package com.openjiuwen.distribution.search.config;

import com.openjiuwen.distribution.search.client.*;
import com.openjiuwen.distribution.search.retrieval.*;
import com.openjiuwen.common.data.service.*;
import com.openjiuwen.common.search.AssetSearchService;
import com.openjiuwen.common.security.AssetAccessEvaluator;
import com.openjiuwen.common.trace.TraceTaskDecorator;
import jakarta.validation.Validation;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.*;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 条件装配及Boot线程池兼容测试；启用时也不在启动阶段连接外部服务。 */
class SearchConfigurationTest {
    @TempDir Path directory;
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class)).withUserConfiguration(Components.class);
    @Test @DisplayName("关闭检索仍有SQL降级门面，无外部客户端，原应用线程池保留")
    void disabledStillProvidesFacade() {
        context.run(ctx -> {
            assertThat(ctx).hasNotFailed().hasSingleBean(AssetSearchService.class).doesNotHaveBean(EmbeddingClient.class)
                    .doesNotHaveBean(VectorIndexClient.class).doesNotHaveBean(Bm25IndexClient.class);
            assertThat(ctx.containsBean("applicationTaskExecutor")).isTrue();
        });
    }
    @Test @DisplayName("开启检索只创建客户端，不需要真实服务连通，不影响applicationTaskExecutor")
    void enabledIsLazyAndKeepsExistingExecutor() {
        context.withPropertyValues("skillhub.search.enabled=true", "skillhub.search.local-directory=" + directory.toString().replace('\\', '/')).run(ctx -> {
            assertThat(ctx).hasNotFailed().hasSingleBean(EmbeddingClient.class).hasSingleBean(VectorIndexClient.class).hasSingleBean(Bm25IndexClient.class);
            assertThat(ctx.containsBean("applicationTaskExecutor")).isTrue(); assertThat(ctx.getBean(Bm25IndexClient.class).isReady()).isFalse();
        });
    }
    @Test @DisplayName("默认768维配置合法，地址内嵌凭据、非法权重和无期限调用拒绝")
    void validatesConfiguration() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator(); var props = new SearchProperties(); assertThat(validator.validate(props)).isEmpty();
            props.setEmbeddingEndpoint("http://user:password@localhost/embeddings"); assertThat(validator.validate(props)).isNotEmpty();
            props = new SearchProperties(); props.setBm25Weight(Double.NaN); assertThat(validator.validate(props)).isNotEmpty();
            props = new SearchProperties(); props.setQueryTimeout(java.time.Duration.ZERO); assertThat(validator.validate(props)).isNotEmpty();
        }
    }
    /** 仅注册本项真实组件，数据库和鉴权边界使用测试替身。 */
    @Configuration(proxyBeanMethods = false)
    @Import({SearchConfiguration.class, HttpEmbeddingClient.class, MilvusIndexClient.class, LuceneBm25Index.class,
            HybridSearchService.class, RrfFusionService.class, RetrievalSettingsService.class, SearchQueryExecutor.class, DefaultAssetSearchService.class})
    static class Components {
        @Bean MarketAssetsService assets() { return mock(MarketAssetsService.class); }
        @Bean SiteConfigService config() { return mock(SiteConfigService.class); }
        @Bean AssetAccessEvaluator access() { return mock(AssetAccessEvaluator.class); }
        @Bean TraceTaskDecorator traces() { return new TraceTaskDecorator(); }
        @Bean com.fasterxml.jackson.databind.ObjectMapper mapper() { return com.openjiuwen.distribution.search.SearchTestData.mapper(); }
    }
}
