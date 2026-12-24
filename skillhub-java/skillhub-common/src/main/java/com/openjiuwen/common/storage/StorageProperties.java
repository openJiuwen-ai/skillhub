package com.openjiuwen.common.storage;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** 私有对象存储配置。凭证支持环境变量覆盖及YAML默认值，不生成包含凭证的toString。 */
@Getter
@Setter
@ConfigurationProperties("skillhub.storage")
public class StorageProperties {
    /** 内部 S3/MinIO 地址，留空使用 AWS 默认端点。 */
    private String endpoint;
    /** 对客户端可达的签名地址，留空沿用内部地址。 */
    private String publicEndpoint;
    /** 已由运维创建并设为私有的桶。 */
    private String bucket;
    /** S3 签名区域。 */
    private String region = "us-east-1";
    /** 可选静态凭证，均为空时使用 AWS 默认凭证链。 */
    private String accessKey;
    /** 访问密钥，不得记录到日志。 */
    private String secretKey;
    /** MinIO 默认采用路径形式访问。 */
    private boolean pathStyle = true;
    /** 单次调用总超时，限制重试累计耗时。 */
    private Duration callTimeout = Duration.ofSeconds(60);
    /** 每次尝试超时。 */
    private Duration attemptTimeout = Duration.ofSeconds(20);
    /** 链接有效期，必须大于零且不超过五分钟。 */
    private Duration presignTtl = Duration.ofMinutes(5);
    /** 暂存上传上限，流式计数，不依赖客户端声明。 */
    private long maxUploadBytes = 512L * 1024 * 1024;
    /** 每主体每分钟下载请求上限。 */
    private int requestsPerMinute = 60;
}
