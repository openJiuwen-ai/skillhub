package com.openjiuwen.distribution.search.client;

import com.sun.net.httpserver.HttpServer;
import com.openjiuwen.distribution.search.SearchTestData;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.common.error.BizException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

/** 本机HTTP契约测试，默认绝不连接真实模型；覆盖下标、归一化和慢响应体。 */
class HttpEmbeddingClientTest {
    private HttpServer server;
    private ExecutorService workers;
    private SearchProperties props;
    @BeforeEach void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); workers = Executors.newCachedThreadPool();
        server.setExecutor(workers); server.start(); props = SearchTestData.properties();
        props.setEmbeddingEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/embeddings");
    }
    @AfterEach void close() { server.stop(0); workers.shutdownNow(); }
    /** 使用固定本机响应，无需业务表或外部鉴权。 */
    private void response(int status, String body) {
        server.createContext("/v1/embeddings", exchange -> {
            exchange.getRequestBody().readAllBytes(); byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
    }
    @Test @DisplayName("批量下标重排、L2归一化且默认不发送固定模型不需要的dimensions")
    void mapsBatchResponseAndNormalizes() {
        var request = new AtomicReference<String>();
        var upgrade = new AtomicReference<String>();
        server.createContext("/v1/embeddings", exchange -> {
            upgrade.set(exchange.getRequestHeaders().getFirst("Upgrade"));
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = "{\"data\":[{\"index\":1,\"embedding\":[0,2]},{\"index\":0,\"embedding\":[3,4]}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
        var result = new HttpEmbeddingClient(props, SearchTestData.mapper()).embed(List.of("数据库", "销售"));
        assertThat(result.get(0)).containsExactly(.6f, .8f); assertThat(result.get(1)).containsExactly(0f, 1f);
        assertThat(request.get()).contains("test-model", "\"encoding_format\":\"float\"").doesNotContain("dimensions");
        assertThat(upgrade.get()).as("兼容实际vLLM，禁止h2c升级导致请求体丢失").isNull();
    }
    @ParameterizedTest @ValueSource(strings = {"null", "{}", "{\"data\":[{\"index\":0,\"embedding\":[0,0]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[1]}]}", "{\"data\":[{\"index\":1,\"embedding\":[1,2]}]}",
            "{\"data\":[{\"index\":0,\"embedding\":[\"NaN\",2]}]}", "{\"data\":[{\"index\":0,\"embedding\":[1e999,2]}]}",
            "{\"data\":[{\"index\":1,\"index\":0,\"embedding\":[1,2]}]}"})
    @DisplayName("空结构、错维度、零向量、越界、非有限值及重复JSON字段全部拒绝")
    void rejectsInvalidOutput(String body) {
        response(200, body);
        assertThatThrownBy(() -> new HttpEmbeddingClient(props, SearchTestData.mapper()).embed(List.of("test")))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10009));
    }
    @Test @DisplayName("重复下标不能把两条向量错误绑定到同一输入")
    void rejectsDuplicateIndex() {
        response(200, "{\"data\":[{\"index\":0,\"embedding\":[1,2]},{\"index\":0,\"embedding\":[2,1]}]}");
        assertThatThrownBy(() -> new HttpEmbeddingClient(props, SearchTestData.mapper()).embed(List.of("one", "two"))).isInstanceOf(BizException.class);
    }
    @ParameterizedTest @ValueSource(ints = {301, 401, 429, 500}) @DisplayName("错误或重定向不回显服务响应与凭据")
    void hidesExternalError(int status) {
        response(status, "sensitive-detail");
        assertThatThrownBy(() -> new HttpEmbeddingClient(props, SearchTestData.mapper()).embed(List.of("test")))
                .isInstanceOf(BizException.class).hasMessageNotContaining("sensitive-detail");
    }
    @Test @DisplayName("总超时覆盖已收到响应头但响应体未结束")
    void boundsResponseBodyTime() {
        server.createContext("/v1/embeddings", exchange -> {
            exchange.getRequestBody().readAllBytes(); exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write('{'); exchange.getResponseBody().flush();
            try { Thread.sleep(1500); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThatThrownBy(() ->
                new HttpEmbeddingClient(props, SearchTestData.mapper()).embed(List.of("test"), Duration.ofMillis(100))).isInstanceOf(BizException.class));
    }
    @Test @DisplayName("超大响应体被限额，不进入无限缓冲")
    void boundsResponseBytes() {
        response(200, " ".repeat(16 * 1024 * 1024 + 1));
        assertThatThrownBy(() -> new HttpEmbeddingClient(props, SearchTestData.mapper()).embed(List.of("test"))).isInstanceOf(BizException.class);
    }
}
