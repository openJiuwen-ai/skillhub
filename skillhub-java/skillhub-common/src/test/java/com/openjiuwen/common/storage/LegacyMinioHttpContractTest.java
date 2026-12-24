package com.openjiuwen.common.storage;

import com.openjiuwen.common.error.BizException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.*;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

/** 模拟旧MinIO拒绝条件创建、普通PUT会覆盖，证明新分配目标不会重复写入同一路径。 */
class LegacyMinioHttpContractTest {
    @Test void freshTargetsWorkWithLegacyServerWithoutWeakeningVersionKeys() throws Exception {
        var objects = new ConcurrentHashMap<String, byte[]>(); var puts = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/skillhub/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (exchange.getRequestMethod().equals("PUT")) {
                    puts.incrementAndGet(); byte[] bytes = exchange.getRequestBody().readAllBytes();
                    if (exchange.getRequestHeaders().getFirst("If-None-Match") != null) { exchange.sendResponseHeaders(404, -1); return; }
                    if (String.valueOf(exchange.getRequestHeaders().getFirst("Content-Encoding")).contains("aws-chunked")) bytes = S3HttpContractTest.decodeAwsChunks(bytes);
                    objects.put(path, bytes); exchange.getResponseHeaders().set("ETag", "\"" + org.springframework.util.DigestUtils.md5DigestAsHex(bytes) + "\""); exchange.sendResponseHeaders(200, -1); return;
                }
                byte[] bytes = objects.get(path); if (bytes == null) { exchange.sendResponseHeaders(404, -1); return; }
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(bytes.length));
                exchange.getResponseHeaders().set("ETag", "\"" + org.springframework.util.DigestUtils.md5DigestAsHex(bytes) + "\"");
                exchange.sendResponseHeaders(200, exchange.getRequestMethod().equals("HEAD") ? -1 : bytes.length);
                if (!exchange.getRequestMethod().equals("HEAD")) exchange.getResponseBody().write(bytes);
            }
        });
        server.start(); var properties = new StorageProperties(); properties.setBucket("skillhub"); properties.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test-secret")); var config = new S3Config();
        try (var client = config.storageS3Client(properties, credentials); var signer = config.storageS3Presigner(properties, credentials)) {
            var storage = new S3StorageServiceImpl(client, signer, properties); var first = StorageWriteScope.allocate().packageFile("a", "1.0.0");
            storage.uploadFresh(first, new ByteArrayInputStream(new byte[]{1,2,3}), 3, "application/zip", Map.of());
            assertThatThrownBy(() -> storage.uploadFresh(first, new ByteArrayInputStream(new byte[]{9}), 1, "application/zip", Map.of())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10010));
            var other = StorageWriteScope.allocate().packageFile("a", "1.0.0"); storage.uploadFresh(other, new ByteArrayInputStream(new byte[]{9}), 1, "application/zip", Map.of());
            try (var input = storage.open(first.key(), null)) { assertThat(input.readAllBytes()).containsExactly(1,2,3); }
            assertThat(storage.metadata(first.key()).size()).isEqualTo(3); assertThat(other.key()).isNotEqualTo(first.key()); assertThat(puts.get()).isEqualTo(2);
            assertThatThrownBy(() -> storage.upload("pkg/a/1.0.0/package.zip", new ByteArrayInputStream(new byte[]{9}), 1, "application/zip", Map.of())).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(10009));
            assertThat(objects).hasSize(2);
        } finally { server.stop(0); }
    }
}
