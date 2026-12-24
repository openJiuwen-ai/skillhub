package com.openjiuwen.governance.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 审计日志：字段与前端列表“时间、操作对象（显示名+包名）、对象类型、版本、操作类型、状态、操作人、来源、耗时、操作时间”一一对应；不可更新删除
 * <p>对应表：audit_logs</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("audit_logs")
public class AuditLogs implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 日志 ID，ULID（时间有序字符串） */
    @TableId(value = "audit_id", type = IdType.ASSIGN_ID)
    private String auditId;

    /** 对象类型（列表第 3 列）：asset 资产 / group 群组 / user 用户 / config 配置 / scan 扫描 / review 审核 */
    @TableField("object_type")
    private String objectType;

    /** 对象 ID（多态关联：object_type=asset/group/user/config/scan/review 时分别关联 market_assets.asset_id / market_groups.group_id / users.user_id / site_config.config_key / market_asset_scans.scan_id / market_review_records.review_record_id；仅用于按对象过滤查询） */
    @TableField("object_id")
    private String objectId;

    /** 对象显示名（列表第 2 列第一行，现实名），如 SQL 审核助手 */
    @TableField("object_name")
    private String objectName;

    /** 对象包名（列表第 2 列第二行），如 sql-reviewer */
    @TableField("object_package")
    private String objectPackage;

    /** 对象版本号（列表第 4 列），如 1.0.0 */
    @TableField("object_version")
    private String objectVersion;

    /** 操作类型（列表第5列），使用公共AuditOperationType编码，含发布、审核及版本下架/恢复。 */
    @TableField("operation_type")
    private String operationType;

    /** 操作状态（列表第 6 列）：success 成功 / failed 失败 */
    @TableField("status")
    private String status;

    /** 操作人用户 ID，关联 users.user_id（列表第 7 列第二行，如 u_1001） */
    @TableField("operator_id")
    private String operatorId;

    /** 操作人名称（列表第 7 列第一行，如 张启明） */
    @TableField("operator_name")
    private String operatorName;

    /** 来源（列表第 8 列）：web 页面 / api 接口 / cli 命令行 / system 系统 */
    @TableField("source")
    private String source;

    /** 操作耗时（列表第 9 列），毫秒 */
    @TableField("duration_ms")
    private Integer durationMs;

    /** 操作时间（列表第 10 列，北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
