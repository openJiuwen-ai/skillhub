package com.openjiuwen.marketplace.review.engine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 扫描服务请求头与请求体模板渲染器。
 *
 * <p>支持占位符：{@code ${asset_id}}、{@code ${version_id}}、{@code ${version}}、
 * {@code ${file_path}}、{@code ${asset_type}}；未识别的占位符保持原样。
 */
@Component
public class ScanTemplateRenderer {

    /** 占位符格式 */
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("\\$\\{([A-Za-z0-9_]+)}");

    /** 请求头 JSON 类型 */
    private static final TypeReference<LinkedHashMap<String, Object>> HEADERS_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;

    /**
     * 构造模板渲染器。
     *
     * @param objectMapper JSON 序列化器
     */
    public ScanTemplateRenderer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 渲染请求头模板。
     *
     * @param headersJson 请求头 JSON 模板
     * @param target      扫描目标信息
     * @return 渲染后的请求头集合
     * @throws IllegalArgumentException JSON 格式非法或请求头值类型非法时抛出
     */
    public Map<String, String> renderHeaders(String headersJson, ReviewTarget target) {
        if (headersJson == null || headersJson.isBlank()) {
            return Collections.emptyMap();
        }
        LinkedHashMap<String, Object> rawHeaders;
        try {
            rawHeaders = objectMapper.readValue(headersJson, HEADERS_TYPE);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("headers_json 解析失败", ex);
        }
        if (rawHeaders == null || rawHeaders.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> variables = buildVariables(target);
        Map<String, String> headers = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawHeaders.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                throw new IllegalArgumentException("请求头名称不能为空");
            }
            Object value = entry.getValue();
            if (value == null || value instanceof Map || value instanceof Iterable) {
                throw new IllegalArgumentException("请求头值必须为简单类型: " + entry.getKey());
            }
            headers.put(entry.getKey(), replacePlaceholders(String.valueOf(value), variables));
        }
        return Collections.unmodifiableMap(headers);
    }

    /**
     * 渲染请求体模板。
     *
     * @param bodyTemplate 请求体模板
     * @param target       扫描目标信息
     * @return 渲染后的请求体，模板为空时返回 null
     */
    public String renderBody(String bodyTemplate, ReviewTarget target) {
        if (bodyTemplate == null || bodyTemplate.isBlank()) {
            return null;
        }
        return replacePlaceholders(bodyTemplate, buildVariables(target));
    }

    /**
     * 构造占位符变量集合。
     *
     * @param target 扫描目标信息
     * @return 变量集合
     */
    private Map<String, String> buildVariables(ReviewTarget target) {
        Map<String, String> variables = new LinkedHashMap<>();
        variables.put("asset_id", nullToEmpty(target.assetId()));
        variables.put("version_id", nullToEmpty(target.versionId()));
        variables.put("version", nullToEmpty(target.version()));
        variables.put("file_path", nullToEmpty(target.filePath()));
        variables.put("asset_type", nullToEmpty(target.assetType()));
        return variables;
    }

    /**
     * 替换模板中的占位符，未识别的占位符保持原样。
     *
     * @param template  模板文本
     * @param variables 变量集合
     * @return 替换结果
     */
    private String replacePlaceholders(String template, Map<String, String> variables) {
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(template);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String replacement = variables.containsKey(key) ? variables.get(key) : matcher.group(0);
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    /**
     * null 转为空字符串。
     *
     * @param value 原值
     * @return 非空字符串
     */
    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
