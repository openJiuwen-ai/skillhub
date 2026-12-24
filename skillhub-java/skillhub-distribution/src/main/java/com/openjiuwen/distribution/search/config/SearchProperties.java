package com.openjiuwen.distribution.search.config;

import com.openjiuwen.common.log.Sensitive;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import java.net.URI;
import java.time.Duration;

/** 检索配置：实际部署使用768维模型；敏感凭据由环境注入，不写入索引和日志。 */
@Getter
@Setter
@Validated
@ConfigurationProperties("skillhub.search")
public class SearchProperties {
    /** 未启用时只提供数据库LIKE降级门面，不创建外部客户端。 */
    private boolean enabled;
    /** OpenAI 兼容向量接口；实际地址通过环境变量注入。 */
    @NotBlank private String embeddingEndpoint = "http://localhost:8004/v1/embeddings";
    /** 模型名称同时用作 model_version，换模型必须全量重建。 */
    @NotBlank private String embeddingModel = "Dmeta-embedding-zh";
    /** 当前服务无需密钥，后续开启鉴权时通过环境变量提供。 */
    @Sensitive private String embeddingApiKey = "";
    /** 实测每条输出768个浮点数；只调整本地配置不能改变模型真实输出。 */
    @Min(1) @Max(16384) private int dimensions = 768;
    /** 当前模型请求省略 dimensions，兼容固定维度模型。 */
    private boolean sendDimensions;
    /** 批量写入场景的输入限制，实际模型上下文超限由服务明确拒绝。 */
    @Min(1) @Max(32) private int embeddingBatchSize = 16;
    @Min(512) @Max(32768) private int maxInputChars = 4096;
    /** 批量向量化的总期限，在线检索会使用更短的剩余预算。 */
    private Duration embeddingTimeout = Duration.ofSeconds(5);
    /** Milvus 2.5.13 服务地址；实际地址通过环境变量注入。 */
    @NotBlank private String milvusUri = "http://localhost:19530";
    @Pattern(regexp = "[A-Za-z_][A-Za-z0-9_]{0,127}") private String milvusDatabase = "skillhub";
    @Pattern(regexp = "[A-Za-z_][A-Za-z0-9_]{0,127}") private String collection = "market_asset_vectors";
    /** 账号可配置；账号与密码均不提供代码默认值。 */
    private String milvusUsername = "";
    @Sensitive private String milvusPassword = "";
    /** SDK控制面和写入期限，在线查询另外受总预算及中断约束。 */
    private Duration milvusTimeout = Duration.ofSeconds(5);
    /** 两路并行召回的总预算，目标遵循设计的搜索P95 500ms；回表耗时单独监测。 */
    private Duration queryTimeout = Duration.ofMillis(500);
    /** 当前节点工作目录，每个实例应使用自己的可写目录。 */
    @NotBlank private String localDirectory = "./data/search";
    /** 独立有界线程池，不影响Boot应用线程池及现有异步任务装配。 */
    @Min(2) @Max(64) private int queryThreads = 8;
    @Min(1) @Max(1024) private int queryQueueCapacity = 64;
    /** 站点配置优先覆盖这两个环境绑定默认值。 */
    @Min(1) @Max(10000) private int rrfK = 60;
    @DecimalMin("0.0") @DecimalMax("1.0") private double bm25Weight = 0.5;

    /** 地址、期限及UTF-8模型标识约束在启动时检查；关闭开关允许不配置凭据。 */
    @AssertTrue(message = "检索地址、模型标识或超时配置不合法")
    public boolean isConfigurationValid() {
        return endpoint(embeddingEndpoint) && endpoint(milvusUri) && embeddingModel != null
                && !embeddingModel.isBlank() && embeddingModel.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 64
                && positive(embeddingTimeout, 30000) && positive(milvusTimeout, 30000)
                && positive(queryTimeout, 10000) && Double.isFinite(bm25Weight);
    }
    /** 地址不允许内嵌凭据、查询串或片段，认证使用专用字段。 */
    private boolean endpoint(String value) {
        if (value == null) return false;
        try {
            var uri = URI.create(value);
            return ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException ex) { return false; }
    }
    /** 期限不得为零或无限等待。 */
    private boolean positive(Duration value, long maxMillis) {
        return value != null && value.toMillis() >= 1 && value.compareTo(Duration.ofMillis(maxMillis)) <= 0;
    }
}
