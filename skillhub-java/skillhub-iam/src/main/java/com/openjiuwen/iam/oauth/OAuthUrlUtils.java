package com.openjiuwen.iam.oauth;

import org.springframework.util.StringUtils;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OAuth 地址拼装工具。
 */
public final class OAuthUrlUtils {

    /** 工具类禁止实例化。 */
    private OAuthUrlUtils() {
    }

    /**
     * 向地址追加查询参数，保留已有查询串与 fragment。
     *
     * <p>参数值按 UTF-8 做 application/x-www-form-urlencoded 编码，效果与 Python {@code urlencode} 一致；
     * 与 Python {@code _append_query_params} 一样先合并原有查询参数（同名参数由新值覆盖），新增参数放在
     * fragment 之前，避免回跳地址已有 query（如本地客户端的 client_state）时出现重复参数。
     *
     * @param url    原始地址
     * @param params 待追加参数
     * @return 追加参数后的完整地址
     */
    public static String appendQueryParams(String url, Map<String, String> params) {
        if (!StringUtils.hasText(url)) {
            throw new IllegalArgumentException("待拼装的地址不能为空");
        }
        String base = url.trim();
        String fragment = "";
        int fragmentIndex = base.indexOf('#');
        if (fragmentIndex >= 0) {
            fragment = base.substring(fragmentIndex);
            base = base.substring(0, fragmentIndex);
        }
        // 保留已有 query 的顺序，新增参数覆盖同名键，效果与 Python parse_qsl + update + urlencode 一致
        Map<String, String> mergedQuery = new LinkedHashMap<>();
        int queryIndex = base.indexOf('?');
        if (queryIndex >= 0) {
            String existingQuery = base.substring(queryIndex + 1);
            base = base.substring(0, queryIndex);
            if (!existingQuery.isEmpty()) {
                for (String pair : existingQuery.split("&")) {
                    if (pair.isEmpty()) {
                        continue;
                    }
                    int equalsIndex = pair.indexOf('=');
                    String key = equalsIndex >= 0 ? pair.substring(0, equalsIndex) : pair;
                    String value = equalsIndex >= 0 ? pair.substring(equalsIndex + 1) : "";
                    mergedQuery.put(decodeQueryPart(key), decodeQueryPart(value));
                }
            }
        }
        if (params != null) {
            for (Map.Entry<String, String> entry : params.entrySet()) {
                mergedQuery.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
            }
        }
        if (mergedQuery.isEmpty()) {
            return base + fragment;
        }
        StringBuilder query = new StringBuilder();
        for (Map.Entry<String, String> entry : mergedQuery.entrySet()) {
            if (query.length() > 0) {
                query.append('&');
            }
            query.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return base + "?" + query + fragment;
    }

    /**
     * 解码查询串片段；畸形编码时按原值保留，避免拼装回跳地址时抛异常。
     *
     * @param value 已编码的查询串片段
     * @return 解码后的文本
     */
    private static String decodeQueryPart(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return value;
        }
    }
}
