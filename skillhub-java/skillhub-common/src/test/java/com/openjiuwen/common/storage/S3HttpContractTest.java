package com.openjiuwen.common.storage;

import com.openjiuwen.common.error.BizException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;

/** 通过本机 HTTP 服务验证真实 SDK 请求头与字节流，不依赖真实 MinIO 或云账号。 */
class S3HttpContractTest {
    @Test
    @DisplayName("真实SDK条件PUT不会覆盖已存在对象，HEAD及GET保持原始字节")
    void conditionalPutAndStreamContract() throws Exception {
        var object = new AtomicReference<byte[]>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/skillhub/pkg/a/1.0.0/package.zip", exchange -> {
            try (exchange) {
                String method = exchange.getRequestMethod();
                if ("PUT".equals(method)) {
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    // SDK 使用 AWS 带签名分块传输，模拟服务端需先还原对象字节。
                    if (String.valueOf(exchange.getRequestHeaders().getFirst("Content-Encoding")).contains("aws-chunked")) {
                        body = decodeAwsChunks(body);
                    }
                    boolean conditional = "*".equals(exchange.getRequestHeaders().getFirst("If-None-Match"));
                    if (!conditional || !object.compareAndSet(null, body)) {
                        byte[] xml = "<Error><Code>PreconditionFailed</Code></Error>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/xml");
                        exchange.sendResponseHeaders(412, xml.length);
                        exchange.getResponseBody().write(xml);
                        return;
                    }
                    exchange.getResponseHeaders().set("ETag", "\"5289df737df57326fcdd22597afb1fac\"");
                    exchange.sendResponseHeaders(200, -1);
                    return;
                }
                byte[] body = object.get();
                exchange.getResponseHeaders().set("Content-Type", "application/zip");
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(body.length));
                exchange.getResponseHeaders().set("ETag", "\"5289df737df57326fcdd22597afb1fac\"");
                exchange.sendResponseHeaders(200, "HEAD".equals(method) ? -1 : body.length);
                if (!"HEAD".equals(method)) {
                    exchange.getResponseBody().write(body);
                }
            }
        });
        server.start();
        var properties = new StorageProperties();
        properties.setBucket("skillhub");
        properties.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test-secret"));
        var config = new S3Config();
        try (var client = config.storageS3Client(properties, credentials);
             var signer = config.storageS3Presigner(properties, credentials)) {
            var storage = new S3StorageServiceImpl(client, signer, properties);
            String key = "pkg/a/1.0.0/package.zip";
            storage.upload(key, new ByteArrayInputStream(new byte[]{1, 2, 3}), 3, "application/zip", Map.of());
            assertThatThrownBy(() -> storage.upload(key, new ByteArrayInputStream(new byte[]{9}), 1, "application/zip", Map.of()))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10010));
            assertThat(storage.metadata(key).size()).isEqualTo(3);
            try (var input = storage.open(key, null)) {
                assertThat(input.readAllBytes()).containsExactly(1, 2, 3);
            }
        } finally {
            server.stop(0);
        }
    }

    /** 仅用于测试服务器，解析 AWS 签名分块帧，忽略每帧附带的签名文本。 */
    static byte[] decodeAwsChunks(byte[] wireBytes) {
        String framing = new String(wireBytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        var body = new java.io.ByteArrayOutputStream();
        int offset = 0;
        while (offset < wireBytes.length) {
            int lineEnd = framing.indexOf("\r\n", offset);
            String header = framing.substring(offset, lineEnd).split(";", 2)[0];
            int length = Integer.parseInt(header, 16);
            if (length == 0) {
                break;
            }
            int start = lineEnd + 2;
            body.write(wireBytes, start, length);
            offset = start + length + 2;
        }
        return body.toByteArray();
    }
}
