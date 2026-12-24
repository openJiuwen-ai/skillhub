package com.openjiuwen.marketplace.review.engine;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * 外部扫描服务 HTTP 调用抽象，便于替换实现与单元测试。
 */
public interface ScanHttpClient {

    /**
     * 执行一次 HTTP 请求。
     *
     * @param request 请求参数
     * @return HTTP 响应
     */
    Response execute(Request request);

    /**
     * HTTP 请求参数。
     *
     * @param method  请求方法，仅支持 GET / POST
     * @param uri     请求地址
     * @param headers 请求头
     * @param body    请求体，GET 请求为 null
     * @param timeout 请求超时时间
     */
    record Request(String method, URI uri, Map<String, String> headers, String body, Duration timeout) {

        /**
         * 校验并规范化请求参数。
         */
        public Request {
            Objects.requireNonNull(method, "method 不能为空");
            Objects.requireNonNull(uri, "uri 不能为空");
            Objects.requireNonNull(timeout, "timeout 不能为空");
            headers = headers == null ? Map.of() : Map.copyOf(headers);
        }
    }

    /**
     * HTTP 响应。
     *
     * @param statusCode 响应状态码
     * @param body       响应体文本
     */
    record Response(int statusCode, String body) {
    }

    /**
     * 扫描服务 HTTP 调用异常（连接失败、超时、中断等）。
     */
    class ScanHttpException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * 使用错误信息构造异常。
         *
         * @param message 错误信息
         */
        public ScanHttpException(String message) {
            super(message);
        }

        /**
         * 使用错误信息与根因构造异常。
         *
         * @param message 错误信息
         * @param cause   根因异常
         */
        public ScanHttpException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
