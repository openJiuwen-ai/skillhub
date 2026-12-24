package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 审计日志列表项。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditLogListItemResponse {

    /** 审计日志 ID */
    private String auditId;

    /** 对象类型：asset / group / user / config / scan / review */
    private String objectType;

    /** 对象 ID */
    private String objectId;

    /** 对象显示名 */
    private String objectName;

    /** 对象包名 */
    private String objectPackage;

    /** 对象版本 */
    private String objectVersion;

    /** 操作类型 */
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

    /** 操作时间（北京时间） */
    private LocalDateTime createTime;
}
