package com.openjiuwen.marketplace.review.engine;

import com.openjiuwen.marketplace.entity.MarketScanEndpoints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * 扫描节点调度器：校验扫描服务配置、渲染请求模板并调用外部扫描服务，按配置执行失败重试。
 */
@Component
public class ScanNodeDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ScanNodeDispatcher.class);

    /** 未配置超时时间时的默认值（秒） */
    private static final int DEFAULT_TIMEOUT_SECONDS = 600;

    /** 单条错误信息中响应体的最大长度 */
    private static final int MAX_ERROR_BODY_LENGTH = 500;

    /** 成功扫描结论的最大长度，避免外部服务返回超大响应体 */
    private static final int MAX_VERDICT_LENGTH = 4000;

    private final ScanHttpClient httpClient;
    private final ScanTemplateRenderer templateRenderer;
    private final ScanEndpointUrlValidator endpointUrlValidator;

    /**
     * 构造扫描节点调度器。
     *
     * @param httpClient            HTTP 调用客户端
     * @param templateRenderer      模板渲染器
     * @param endpointUrlValidator  扫描服务地址校验器
     */
    public ScanNodeDispatcher(ScanHttpClient httpClient, ScanTemplateRenderer templateRenderer,
                              ScanEndpointUrlValidator endpointUrlValidator) {
        this.httpClient = httpClient;
        this.templateRenderer = templateRenderer;
        this.endpointUrlValidator = endpointUrlValidator;
    }

    /**
     * 执行单个扫描节点，失败时按扫描服务配置的重试次数重试。
     *
     * @param endpoint 扫描服务配置
     * @param target   扫描目标信息
     * @return 节点执行结果
     */
    public ScanNodeResult execute(MarketScanEndpoints endpoint, ReviewTarget target) {
        if (endpoint == null) {
            return ScanNodeResult.failure("扫描服务不存在");
        }
        if (!Integer.valueOf(1).equals(endpoint.getEnabled())) {
            return ScanNodeResult.failure("扫描服务已停用: " + endpoint.getName());
        }
        String method = endpoint.getMethod() == null ? "" : endpoint.getMethod().trim().toUpperCase(Locale.ROOT);
        if (!"GET".equals(method) && !"POST".equals(method)) {
            return ScanNodeResult.failure("扫描服务请求方法仅支持 GET/POST: " + endpoint.getMethod());
        }
        URI uri;
        try {
            uri = endpointUrlValidator.validateForRequest(endpoint.getUrl());
        } catch (IllegalArgumentException ex) {
            return ScanNodeResult.failure("扫描服务地址非法: " + ex.getMessage());
        }
        int timeoutSeconds = endpoint.getTimeoutSec() == null ? DEFAULT_TIMEOUT_SECONDS : endpoint.getTimeoutSec();
        if (timeoutSeconds <= 0) {
            return ScanNodeResult.failure("扫描服务超时时间必须大于 0");
        }
        int retryTimes = endpoint.getRetryTimes() == null ? 0 : endpoint.getRetryTimes();
        if (retryTimes < 0) {
            return ScanNodeResult.failure("扫描服务重试次数不能为负数");
        }
        Map<String, String> headers;
        String body;
        try {
            headers = templateRenderer.renderHeaders(endpoint.getHeadersJson(), target);
            body = "POST".equals(method) ? templateRenderer.renderBody(endpoint.getBodyTemplate(), target) : null;
        } catch (IllegalArgumentException ex) {
            return ScanNodeResult.failure("扫描服务模板配置错误: " + ex.getMessage());
        }
        int totalAttempts = retryTimes + 1;
        Duration timeout = Duration.ofSeconds(timeoutSeconds);
        String lastError = null;
        for (int attempt = 1; attempt <= totalAttempts; attempt++) {
            ScanHttpClient.Request request = new ScanHttpClient.Request(method, uri, headers, body, timeout);
            try {
                ScanHttpClient.Response response = httpClient.execute(request);
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    return ScanNodeResult.success(truncateVerdict(response.body()));
                }
                lastError = "HTTP " + response.statusCode() + errorBodySuffix(response.body());
            } catch (ScanHttpClient.ScanHttpException ex) {
                lastError = ex.getMessage();
            }
            log.warn("扫描节点执行失败 endpointId={}, endpointName={}, attempt={}/{}, error={}",
                    endpoint.getEndpointId(), endpoint.getName(), attempt, totalAttempts, lastError);
        }
        return ScanNodeResult.failure("扫描服务调用失败（共尝试 " + totalAttempts + " 次）: " + lastError);
    }

    /**
     * 截断成功扫描结论，避免外部服务返回超大响应体。
     *
     * @param verdict 原始结论
     * @return 截断后的结论
     */
    private String truncateVerdict(String verdict) {
        if (verdict == null) {
            return "";
        }
        String normalized = verdict.trim();
        return normalized.length() <= MAX_VERDICT_LENGTH
                ? normalized : normalized.substring(0, MAX_VERDICT_LENGTH) + "...";
    }

    /**
     * 拼接响应体摘要后缀。
     *
     * @param body 响应体
     * @return 摘要后缀
     */
    private String errorBodySuffix(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        String normalized = body.replaceAll("\\s+", " ").trim();
        String summary = normalized.length() <= MAX_ERROR_BODY_LENGTH
                ? normalized : normalized.substring(0, MAX_ERROR_BODY_LENGTH) + "...";
        return ": " + summary;
    }
}
