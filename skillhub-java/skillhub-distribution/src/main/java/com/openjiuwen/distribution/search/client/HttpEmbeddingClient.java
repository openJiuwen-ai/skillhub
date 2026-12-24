package com.openjiuwen.distribution.search.client;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.distribution.search.config.SearchProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** OpenAI兼容embedding适配：有界响应、总超时、下标重排及向量归一化。 */
@Slf4j
@Component
@ConditionalOnProperty(name = "skillhub.search.enabled", havingValue = "true")
public class HttpEmbeddingClient implements EmbeddingClient {
    private static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;
    private final SearchProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http;
    /** 复制公共JSON配置并增加响应限制，不改变全局ObjectMapper；禁止跨地址转发认证头。 */
    public HttpEmbeddingClient(SearchProperties properties, ObjectMapper mapper) {
        this.properties = properties; this.mapper = mapper.copy();
        this.mapper.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.mapper.getFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.mapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(20).build());
        // 当前vLLM部署对h2c升级请求会丢失Body并返回400，明确使用HTTP/1.1保持兼容。
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(properties.getEmbeddingTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }
    /** 批量构建使用配置的调用期限。 */
    @Override public List<List<Float>> embed(List<String> texts) { return embed(texts, properties.getEmbeddingTimeout()); }
    /** 在线调用以更短预算覆盖批量超时，且期限包含响应体读取。 */
    @Override public List<List<Float>> embed(List<String> texts, Duration timeout) {
        if (texts == null || timeout == null || timeout.toMillis() < 1 || texts.size() > properties.getEmbeddingBatchSize()
                || texts.stream().anyMatch(t -> t == null || t.isBlank() || t.length() > properties.getMaxInputChars())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "向量输入或调用期限不合法");
        }
        if (texts.isEmpty()) return List.of();
        Duration deadline = timeout.compareTo(properties.getEmbeddingTimeout()) < 0 ? timeout : properties.getEmbeddingTimeout();
        CompletableFuture<HttpResponse<byte[]>> pending = null;
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", properties.getEmbeddingModel()); body.put("input", texts); body.put("encoding_format", "float");
            if (properties.isSendDimensions()) body.put("dimensions", properties.getDimensions());
            var request = HttpRequest.newBuilder(URI.create(properties.getEmbeddingEndpoint())).timeout(deadline)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
            if (properties.getEmbeddingApiKey() != null && !properties.getEmbeddingApiKey().isBlank()) {
                request.header("Authorization", "Bearer " + properties.getEmbeddingApiKey());
            }
            pending = http.sendAsync(request.build(), info -> new BoundedBody());
            var response = pending.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() != 200) {
                log.warn("embedding service returned status={}", response.statusCode()); throw unavailable();
            }
            JsonNode root = mapper.readTree(response.body());
            if (root == null || !root.path("data").isArray() || root.path("data").size() != texts.size()) throw unavailable();
            var result = new ArrayList<List<Float>>(Collections.nCopies(texts.size(), null));
            for (var item : root.path("data")) {
                var index = item.path("index");
                if (!index.isIntegralNumber() || !index.canConvertToInt() || !item.path("embedding").isArray()) throw unavailable();
                int position = index.intValue();
                if (position < 0 || position >= texts.size() || result.get(position) != null) throw unavailable();
                List<Double> vector = new ArrayList<>();
                for (var value : item.path("embedding")) {
                    if (!value.isNumber()) throw unavailable(); vector.add(value.doubleValue());
                }
                result.set(position, VectorNormalizer.normalize(vector, properties.getDimensions()));
            }
            return List.copyOf(result);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt(); throw unavailable();
        } catch (IOException | ExecutionException | TimeoutException | IllegalArgumentException ex) {
            log.warn("embedding call unavailable type={}", ex.getClass().getSimpleName()); throw unavailable();
        } finally { if (pending != null && !pending.isDone()) pending.cancel(true); }
    }
    /** 外部响应和服务地址不进入错误提示或异常日志。 */
    private BizException unavailable() { return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "文本向量服务暂时不可用"); }

    /** 分块限流响应，防止无限响应体占满内存，取消请求时HTTP层终止接收。 */
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        /** 只在完整响应到达后交给JSON解析。 */
        @Override public CompletionStage<byte[]> getBody() { return body; }
        /** 按块请求，避免无界缓冲。 */
        @Override public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
        /** 超过固定上限立即取消传输。 */
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > MAX_RESPONSE_BYTES - bytes.size()) {
                    subscription.cancel(); body.completeExceptionally(new IOException("embedding响应超限")); return;
                }
                byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        /** 失败交由调用层统一转换为公共错误。 */
        @Override public void onError(Throwable error) { body.completeExceptionally(error); }
        /** 完整且未超限的原始字节。 */
        @Override public void onComplete() { body.complete(bytes.toByteArray()); }
    }
}
