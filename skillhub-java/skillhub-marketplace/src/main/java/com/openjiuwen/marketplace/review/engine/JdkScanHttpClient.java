package com.openjiuwen.marketplace.review.engine;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * 基于 JDK HttpClient 的扫描服务 HTTP 调用实现。
 *
 * <p>连接超时固定 10 秒，单次请求超时由调用方按扫描服务配置传入；
 * 不自动跟随重定向，非 2xx 响应由上层判定为失败；不记录请求头与请求体，避免密钥泄露到日志。
 */
@Component
public class JdkScanHttpClient implements ScanHttpClient {

    /** 建立连接的超时时间 */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient httpClient;

    /**
     * 构造 HTTP 客户端。
     */
    public JdkScanHttpClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 执行 HTTP 请求并返回状态码与响应体文本。
     *
     * @param request 请求参数
     * @return HTTP 响应
     */
    @Override
    public Response execute(Request request) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
                    .timeout(request.timeout());
            String method = request.method().toUpperCase();
            if ("GET".equals(method)) {
                builder.GET();
            } else if ("POST".equals(method)) {
                builder.POST(request.body() == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(request.body(), StandardCharsets.UTF_8));
            } else {
                throw new ScanHttpException("不支持的请求方法: " + request.method());
            }
            Map<String, String> headers = request.headers();
            boolean hasContentType = headers.keySet().stream().anyMatch("Content-Type"::equalsIgnoreCase);
            if (request.body() != null && !hasContentType) {
                builder.header("Content-Type", "application/json; charset=UTF-8");
            }
            headers.forEach(builder::header);
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Response(response.statusCode(), response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ScanHttpException("扫描服务请求被中断", ex);
        } catch (IOException | IllegalArgumentException ex) {
            throw new ScanHttpException("扫描服务请求失败: " + ex.getMessage(), ex);
        }
    }
}
