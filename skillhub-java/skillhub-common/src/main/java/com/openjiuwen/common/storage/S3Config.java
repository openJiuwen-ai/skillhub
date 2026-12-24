package com.openjiuwen.common.storage;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.time.Duration;

/** 按需启用存储能力，内部读写地址与外部签名地址分别配置。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "skillhub.storage.enabled", havingValue = "true")
@EnableConfigurationProperties(StorageProperties.class)
public class S3Config {

    /** 构建凭证提供器，默认凭证链支持 IAM 临时身份。 */
    @Bean
    public AwsCredentialsProvider storageCredentials(StorageProperties properties) {
        validate(properties);
        boolean access = StringUtils.hasText(properties.getAccessKey());
        boolean secret = StringUtils.hasText(properties.getSecretKey());
        if (access != secret) {
            throw new IllegalArgumentException("对象存储访问凭证必须成对配置");
        }
        return access ? StaticCredentialsProvider.create(AwsBasicCredentials.create(
                properties.getAccessKey(), properties.getSecretKey())) : DefaultCredentialsProvider.create();
    }

    /** 创建可自动关闭的同步客户端，禁止在启动时修改 Bucket 权限。 */
    @Bean(destroyMethod = "close")
    public S3Client storageS3Client(StorageProperties properties, AwsCredentialsProvider storageCredentials) {
        var builder = S3Client.builder().region(Region.of(properties.getRegion()))
                .credentialsProvider(storageCredentials)
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(properties.isPathStyle()).build())
                .overrideConfiguration(c -> c.apiCallTimeout(properties.getCallTimeout())
                        .apiCallAttemptTimeout(properties.getAttemptTimeout()));
        if (StringUtils.hasText(properties.getEndpoint())) {
            builder.endpointOverride(endpoint(properties.getEndpoint()));
        }
        return builder.build();
    }

    /** 创建签名器，签名时直接使用外部地址，禁止签名后替换主机。 */
    @Bean(destroyMethod = "close")
    public S3Presigner storageS3Presigner(StorageProperties properties, AwsCredentialsProvider storageCredentials) {
        var builder = S3Presigner.builder().region(Region.of(properties.getRegion()))
                .credentialsProvider(storageCredentials)
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(properties.isPathStyle())
                        .checksumValidationEnabled(false).build());
        String address = StringUtils.hasText(properties.getPublicEndpoint())
                ? properties.getPublicEndpoint() : properties.getEndpoint();
        if (StringUtils.hasText(address)) {
            builder.endpointOverride(endpoint(address));
        }
        return builder.build();
    }

    /** 启用时校验必要配置和资源限制，配置错误直接阻止启动。 */
    private void validate(StorageProperties properties) {
        if (!StringUtils.hasText(properties.getBucket()) || !StringUtils.hasText(properties.getRegion())
                || properties.getPresignTtl() == null || properties.getPresignTtl().compareTo(Duration.ofSeconds(1)) < 0
                || properties.getPresignTtl().compareTo(Duration.ofMinutes(5)) > 0
                || properties.getCallTimeout() == null || properties.getCallTimeout().isNegative()
                || properties.getCallTimeout().isZero() || properties.getAttemptTimeout() == null
                || properties.getAttemptTimeout().isNegative() || properties.getAttemptTimeout().isZero()
                || properties.getMaxUploadBytes() <= 0 || properties.getRequestsPerMinute() <= 0) {
            throw new IllegalArgumentException("对象存储配置不合法，请检查桶、区域、有效期和资源限制");
        }
    }

    /** 校验服务地址，拒绝携带凭证、查询参数或路径的端点。 */
    private URI endpoint(String address) {
        URI uri = URI.create(address);
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || (StringUtils.hasText(uri.getPath()) && !"/".equals(uri.getPath()))) {
            throw new IllegalArgumentException("对象存储端点必须为合法 HTTP(S) 服务地址");
        }
        return uri;
    }
}
