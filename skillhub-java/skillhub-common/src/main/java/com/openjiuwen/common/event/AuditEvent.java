package com.openjiuwen.common.event;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 跨模块审计事件。
 *
 * <p>业务模块只发布事件，不直接写 {@code audit_logs}；由 {@code skillhub-governance}
 * 监听并持久化。字段与 {@code audit_logs} 表保持一致，{@code auditId} 由治理模块生成。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditEvent implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 对象类型：asset / group / user / config / scan / review */
    private String objectType;

    /** 对象 ID */
    private String objectId;

    /** 对象显示名 */
    private String objectName;

    /** 对象包名（资产类操作使用） */
    private String objectPackage;

    /** 对象版本号（资产类操作使用） */
    private String objectVersion;

    /** 操作类型：publish / review_approve / review_reject / user.role.update / user.status.update 等 */
    private String operationType;

    /** 操作状态：success / failed */
    private String status;

    /** 操作人用户 ID */
    private String operatorId;

    /** 操作人名称 */
    private String operatorName;

    /** 来源：web / api / cli / system */
    private String source;

    /** 操作耗时（毫秒） */
    private Integer durationMs;

    /** 操作时间（北京时间）；为空时由审计监听器使用当前时间 */
    private LocalDateTime createTime;
}
