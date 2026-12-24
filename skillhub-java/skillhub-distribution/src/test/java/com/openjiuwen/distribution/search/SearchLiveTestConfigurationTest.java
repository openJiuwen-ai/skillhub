package com.openjiuwen.distribution.search;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.*;

/** 使用临时YAML验证真实联调的配置来源，测试值均为虚构，不连接任何外部服务。 */
class SearchLiveTestConfigurationTest {
    @TempDir Path resources;

    /** 模拟公共/dev/sit配置及占位符，不读取或回显用户密码。 */
    @BeforeEach void setup() throws Exception {
        Files.writeString(resources.resolve("application.yml"), """
                spring:
                  profiles:
                    active: dev
                skillhub:
                  search:
                    milvus-password: ${SKILLHUB_SEARCH_MILVUS_PASSWORD:test-common-value}
                    dimensions: 768
                    embedding-timeout: 3s
                """);
        Files.writeString(resources.resolve("application-dev.yml"), """
                skillhub:
                  search:
                    milvus-password: ${SKILLHUB_SEARCH_MILVUS_PASSWORD:test-dev-value}
                    milvus-database: test_dev
                """);
        Files.writeString(resources.resolve("application-sit.yml"), """
                skillhub:
                  search:
                    milvus-password: ${SKILLHUB_SEARCH_MILVUS_PASSWORD:test-sit-value}
                    milvus-database: test_sit
                """);
    }

    @Test @DisplayName("直接加载公共YAML和默认dev覆盖，保留类型绑定")
    void loadsDefaultProfile() {
        var props = SearchLiveTestConfiguration.load(resources, new MockEnvironment());
        assertThat(props.getMilvusPassword()).isEqualTo("test-dev-value");
        assertThat(props.getMilvusDatabase()).isEqualTo("test_dev");
        assertThat(props.getDimensions()).isEqualTo(768);
        assertThat(props.getEmbeddingTimeout()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test @DisplayName("显式激活sit时采用对应环境配置")
    void respectsExplicitProfile() {
        var props = SearchLiveTestConfiguration.load(resources, new MockEnvironment().withProperty("spring.profiles.active", "sit"));
        assertThat(props.getMilvusPassword()).isEqualTo("test-sit-value");
        assertThat(props.getMilvusDatabase()).isEqualTo("test_sit");
    }

    @Test @DisplayName("环境变量能覆盖YAML占位符默认值")
    void resolvesEnvironmentPlaceholder() {
        var props = SearchLiveTestConfiguration.load(resources, new MockEnvironment().withProperty("SKILLHUB_SEARCH_MILVUS_PASSWORD", "test-environment-value"));
        assertThat(props.getMilvusPassword()).isEqualTo("test-environment-value");
    }

    @Test @DisplayName("直接属性覆盖的优先级高于profile中的YAML")
    void directPropertyOverridesYaml() {
        var props = SearchLiveTestConfiguration.load(resources, new MockEnvironment().withProperty("skillhub.search.milvus-password", "test-property-value"));
        assertThat(props.getMilvusPassword()).isEqualTo("test-property-value");
    }
}
