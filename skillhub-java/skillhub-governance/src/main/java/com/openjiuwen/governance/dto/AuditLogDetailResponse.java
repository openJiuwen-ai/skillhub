package com.openjiuwen.governance.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 审计日志详情。
 *
 * <p>返回完整操作对象、动作、结果与操作人信息；当前 audit_logs 表包含列表与详情所需的
 * 全部字段，详情接口直接返回完整记录。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditLogDetailResponse {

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
