package com.openjiuwen.governance.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.SiteConfig;
import com.openjiuwen.common.data.service.SiteConfigService;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.governance.dto.SiteConfigUpdateRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 站点配置保存服务。
 *
 * <p>只允许修改公开白名单中的可写配置项；校验参数后在同一事务内写 {@code site_config}
 * 并调用 {@link AuditLogWriter} 写审计，成功后失效公开配置缓存。保存接口的控制器在事务提交后
 * 重新读取公开配置返回。
 */
@Service
public class SiteConfigSaveService {

    private static final Logger log = LoggerFactory.getLogger(SiteConfigSaveService.class);

    private static final String AUDIT_OBJECT_CONFIG = "config";
    private static final String AUDIT_OPERATION_UPDATE = "config.update";
    private static final String AUDIT_SOURCE_WEB = "web";
    private static final String AUDIT_STATUS_SUCCESS = "success";
    private static final String AUDIT_STATUS_FAILED = "failed";

    /** 可写布尔开关 */
    private static final Set<String> BOOLEAN_KEYS = Set.of(
            "playground_enabled", "github_star_enabled", "recommender_enabled", "clawhub_compat_enabled",
            "gitcode_oauth_enabled", "github_oauth_enabled", "agentos_oauth_enabled");

    /** 可写整数配置 */
    private static final Set<String> INT_KEYS = Set.of(
            "rec_list_top_k", "hot_list_top_k", "retrieval_rrf_k");

    /** 可写浮点配置 */
    private static final Set<String> DECIMAL_KEYS = Set.of("retrieval_rrf_bm25_weight");

    private static final int MIN_TOP_K = 1;
    private static final int MAX_TOP_K = 200;
    private static final int MIN_RRF_K = 1;
    private static final int MAX_RRF_K = 200;
    private static final double MIN_WEIGHT = 0.0;
    private static final double MAX_WEIGHT = 1.0;

    private final SiteConfigService siteConfigService;

    private final AuditLogWriter auditLogWriter;

    private final SiteConfigQueryService siteConfigQueryService;

    /**
     * 构造站点配置保存服务。
     *
     * @param siteConfigService      共享站点配置表级服务
     * @param auditLogWriter         审计日志写入服务
     * @param siteConfigQueryService 公开配置查询与缓存失效服务
     */
    public SiteConfigSaveService(SiteConfigService siteConfigService,
                                 AuditLogWriter auditLogWriter,
                                 SiteConfigQueryService siteConfigQueryService) {
        this.siteConfigService = siteConfigService;
        this.auditLogWriter = auditLogWriter;
        this.siteConfigQueryService = siteConfigQueryService;
    }

    /**
     * 保存单个站点配置项。
     *
     * @param request  保存请求
     * @param operator 当前管理员
     */
    @Transactional
    public void saveConfig(SiteConfigUpdateRequest request, AccessPrincipal operator) {
        long startNanos = System.nanoTime();
        AccessPrincipal effectiveOperator = requireOperator(operator);
        String configKey = request == null ? null : request.getConfigKey();
        try {
            if (request == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
            }
            String key = requireWritableKey(request.getConfigKey());
            String normalizedValue = normalizeValue(key, request.getConfigValue());
            upsert(key, normalizedValue, effectiveOperator);
            auditLogWriter.write(buildAuditEvent(key, effectiveOperator, AUDIT_STATUS_SUCCESS, startNanos));
            siteConfigQueryService.invalidateCache();
        } catch (RuntimeException ex) {
            writeFailureAudit(configKey, effectiveOperator, startNanos);
            throw ex;
        }
    }

    /**
     * 校验当前操作人。
     *
     * @param operator 访问主体
     * @return 当前主体
     */
    private AccessPrincipal requireOperator(AccessPrincipal operator) {
        if (operator == null || !operator.isUser() || !StringUtils.hasText(operator.getUserId())) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return operator;
    }

    /**
     * 校验配置键是否可写。
     *
     * @param rawKey 原始配置键
     * @return 去除首尾空白后的配置键
     */
    private String requireWritableKey(String rawKey) {
        if (!StringUtils.hasText(rawKey)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "configKey 不能为空");
        }
        String key = rawKey.trim();
        if (!BOOLEAN_KEYS.contains(key) && !INT_KEYS.contains(key) && !DECIMAL_KEYS.contains(key)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "不支持的配置项: " + key);
        }
        return key;
    }

    /**
     * 按配置项类型校验并规范化配置值。
     *
     * @param key   配置键
     * @param value 原始 JSON 值
     * @return 规范化后的 JSON 文本
     */
    private String normalizeValue(String key, JsonNode value) {
        if (value == null || value.isNull()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "配置项 " + key + " 的值不能为空");
        }
        if (BOOLEAN_KEYS.contains(key)) {
            Boolean bool = parseBoolean(value);
            if (bool == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "配置项 " + key + " 必须为布尔值");
            }
            return Boolean.toString(bool);
        }
        if (INT_KEYS.contains(key)) {
            Integer intValue = parseInteger(value);
            if (intValue == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "配置项 " + key + " 必须为整数");
            }
            int min = "rec_list_top_k".equals(key) || "hot_list_top_k".equals(key) ? MIN_TOP_K : MIN_RRF_K;
            int max = "rec_list_top_k".equals(key) || "hot_list_top_k".equals(key) ? MAX_TOP_K : MAX_RRF_K;
            if (intValue < min || intValue > max) {
                throw new BizException(CommonErrorCode.PARAM_INVALID,
                        "配置项 " + key + " 取值范围为 " + min + "-" + max);
            }
            return Integer.toString(intValue);
        }
        Double doubleValue = parseDouble(value);
        if (doubleValue == null || doubleValue < MIN_WEIGHT || doubleValue > MAX_WEIGHT) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "配置项 " + key + " 取值范围为 0-1");
        }
        return Double.toString(doubleValue);
    }

    /**
     * 解析布尔值。
     *
     * @param value JSON 值
     * @return 布尔值；无法解析返回 null
     */
    private Boolean parseBoolean(JsonNode value) {
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isNumber()) {
            int number = value.asInt();
            if (number == 0) {
                return false;
            }
            if (number == 1) {
                return true;
            }
            return null;
        }
        if (value.isTextual()) {
            String text = value.asText().trim();
            if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
                return true;
            }
            if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
                return false;
            }
        }
        return null;
    }

    /**
     * 解析整数。
     *
     * @param value JSON 值
     * @return 整数值；无法解析返回 null
     */
    private Integer parseInteger(JsonNode value) {
        if (value.isIntegralNumber() && value.canConvertToInt()) {
            return value.asInt();
        }
        if (value.isTextual()) {
            try {
                return Integer.parseInt(value.asText().trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    /**
     * 解析有限浮点数。
     *
     * @param value JSON 值
     * @return 浮点值；无法解析或非有限值返回 null
     */
    private Double parseDouble(JsonNode value) {
        double number;
        if (value.isNumber()) {
            number = value.asDouble();
        } else if (value.isTextual()) {
            try {
                number = Double.parseDouble(value.asText().trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        } else {
            return null;
        }
        return Double.isFinite(number) ? number : null;
    }

    /**
     * 插入或更新配置行。
     *
     * @param key             配置键
     * @param normalizedValue 规范化后的 JSON 文本
     * @param operator        操作人
     */
    private void upsert(String key, String normalizedValue, AccessPrincipal operator) {
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        SiteConfig existing = siteConfigService.getById(key);
        boolean saved;
        if (existing == null) {
            SiteConfig row = SiteConfig.builder()
                    .configKey(key)
                    .configValue(normalizedValue)
                    .createdBy(operator.getUserId())
                    .createTime(now)
                    .updateBy(operator.getUserId())
                    .updateTime(now)
                    .build();
            saved = siteConfigService.save(row);
        } else {
            existing.setConfigValue(normalizedValue);
            existing.setUpdateBy(operator.getUserId());
            existing.setUpdateTime(now);
            saved = siteConfigService.updateById(existing);
        }
        if (!saved) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "保存站点配置失败");
        }
    }

    /**
     * 构造配置变更审计事件。
     *
     * @param key         配置键
     * @param operator    操作人
     * @param status      审计状态
     * @param startNanos  开始时间（纳秒）
     * @return 审计事件
     */
    private AuditEvent buildAuditEvent(String key, AccessPrincipal operator, String status, long startNanos) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        return AuditEvent.builder()
                .objectType(AUDIT_OBJECT_CONFIG)
                .objectId(key)
                .objectName(key)
                .operationType(AUDIT_OPERATION_UPDATE)
                .status(status)
                .operatorId(operator.getUserId())
                .operatorName(displayName(operator))
                .source(AUDIT_SOURCE_WEB)
                .durationMs((int) Math.min(durationMs, Integer.MAX_VALUE))
                .createTime(LocalDateTime.now(TimeConstants.ZONE))
                .build();
    }

    /**
     * 写入失败审计；审计失败不能覆盖原始业务异常。
     *
     * @param key         配置键
     * @param operator    操作人
     * @param startNanos  开始时间（纳秒）
     */
    private void writeFailureAudit(String key, AccessPrincipal operator, long startNanos) {
        try {
            auditLogWriter.write(buildAuditEvent(key, operator, AUDIT_STATUS_FAILED, startNanos));
        } catch (RuntimeException ex) {
            log.error("站点配置失败审计写入失败 configKey={}", key, ex);
        }
    }

    /**
     * 当前操作人展示名。
     *
     * @param operator 操作人
     * @return 展示名
     */
    private String displayName(AccessPrincipal operator) {
        if (StringUtils.hasText(operator.getName())) {
            return operator.getName();
        }
        if (StringUtils.hasText(operator.getLogin())) {
            return operator.getLogin();
        }
        return operator.getUserId();
    }
}
