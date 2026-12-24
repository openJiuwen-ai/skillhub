package com.openjiuwen.marketplace.review.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 扫描服务请求头与请求体模板处理：校验格式、敏感请求头脱敏及编辑时保留原敏感值。
 */
@Component
public class ScanHeaderProcessor {

    /** 敏感请求头脱敏占位值 */
    public static final String MASK_VALUE = "******";

    /** 请求头 JSON 类型 */
    private static final TypeReference<LinkedHashMap<String, Object>> HEADERS_TYPE = new TypeReference<>() {
    };

    /** 敏感请求头名称匹配规则 */
    private static final Pattern SENSITIVE_HEADER_NAME = Pattern.compile(
            "(?i).*(authorization|cookie|token|secret|password|passwd|api[-_]?key|credential).*");

    private final ObjectMapper objectMapper;

    /**
     * 构造请求头处理器。
     *
     * @param objectMapper JSON 序列化器
     */
    public ScanHeaderProcessor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 校验收敛请求头 JSON。
     *
     * <p>编辑场景下，前端回传的脱敏占位值会替换为已保存的原始值，避免把脱敏值覆盖写入配置。
     *
     * @param incomingHeadersJson 请求传入的请求头 JSON
     * @param existingHeadersJson 已保存的请求头 JSON，可为空
     * @return 规范化后的请求头 JSON，传入为空时返回 null
     */
    public String normalizeHeaders(String incomingHeadersJson, String existingHeadersJson) {
        if (incomingHeadersJson == null || incomingHeadersJson.isBlank()) {
            return null;
        }
        LinkedHashMap<String, String> incoming = parseHeaders(incomingHeadersJson, true);
        LinkedHashMap<String, String> existing = new LinkedHashMap<>();
        if (existingHeadersJson != null && !existingHeadersJson.isBlank()) {
            try {
                existing = parseHeaders(existingHeadersJson, false);
            } catch (BizException ex) {
                existing = new LinkedHashMap<>();
            }
        }
        LinkedHashMap<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : incoming.entrySet()) {
            String value = entry.getValue();
            if (MASK_VALUE.equals(value) && existing.containsKey(entry.getKey())) {
                value = existing.get(entry.getKey());
            }
            normalized.put(entry.getKey(), value);
        }
        return writeJson(normalized);
    }

    /**
     * 对请求头 JSON 中的敏感请求头做脱敏，用于接口输出。
     *
     * @param headersJson 请求头 JSON
     * @return 脱敏后的请求头 JSON，入参为空或无法解析时返回 null
     */
    public String maskHeaders(String headersJson) {
        if (headersJson == null || headersJson.isBlank()) {
            return null;
        }
        try {
            LinkedHashMap<String, String> headers = parseHeaders(headersJson, false);
            LinkedHashMap<String, String> masked = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (isSensitiveHeader(entry.getKey())) {
                    masked.put(entry.getKey(), MASK_VALUE);
                } else {
                    masked.put(entry.getKey(), entry.getValue());
                }
            }
            return writeJson(masked);
        } catch (BizException ex) {
            return null;
        }
    }

    /**
     * 校验请求体模板 JSON 格式并去除首尾空白。
     *
     * @param bodyTemplate 请求体模板
     * @return 规范化后的请求体模板，传入为空时返回 null
     */
    public String normalizeBodyTemplate(String bodyTemplate) {
        if (bodyTemplate == null || bodyTemplate.isBlank()) {
            return null;
        }
        try {
            objectMapper.readTree(bodyTemplate);
        } catch (JsonProcessingException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体模板格式不正确，请填写合法的 JSON");
        }
        return bodyTemplate.trim();
    }

    /**
     * 判断请求头名称是否敏感。
     *
     * @param name 请求头名称
     * @return 敏感返回 true
     */
    public boolean isSensitiveHeader(String name) {
        return name != null && SENSITIVE_HEADER_NAME.matcher(name).matches();
    }

    /**
     * 解析请求头 JSON 并校验键值格式。
     *
     * @param headersJson 请求头 JSON
     * @param userInput   是否为用户输入（用于区分错误提示）
     * @return 请求头集合
     */
    private LinkedHashMap<String, String> parseHeaders(String headersJson, boolean userInput) {
        LinkedHashMap<String, Object> raw;
        try {
            raw = objectMapper.readValue(headersJson, HEADERS_TYPE);
        } catch (JsonProcessingException ex) {
            if (userInput) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请求头格式不正确，请填写合法的 JSON 对象，例如 {\"Authorization\":\"Bearer xxx\"}");
            }
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求头格式异常，请重新编辑后保存");
        }
        if (raw == null) {
            return new LinkedHashMap<>();
        }
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key == null || key.isBlank()) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请求头名称不能为空");
            }
            if (value == null || value instanceof Map || value instanceof Iterable) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请求头「" + key + "」的值格式不正确，请填写字符串或数字");
            }
            headers.put(key, String.valueOf(value));
        }
        return headers;
    }

    /**
     * 序列化请求头 Map。
     *
     * @param headers 请求头集合
     * @return JSON 字符串
     */
    private String writeJson(Map<String, String> headers) {
        try {
            return objectMapper.writeValueAsString(headers);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("请求头 JSON 序列化失败", ex);
        }
    }
}
