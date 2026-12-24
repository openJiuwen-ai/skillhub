package com.openjiuwen.governance.dto;

import lombok.Data;

/**
 * 审计日志查询参数。
 *
 * <p>通过 Spring MVC 查询参数绑定；canonical 字段优先，同时兼容 snake_case、Python 风格
 * 以及历史接口常用别名。
 */
@Data
public class AuditLogQueryRequest {

    /** 对象类型：asset / group / user / config / scan / review */
    private String objectType;

    /** 对象类型兼容值 */
    private String objectTypeAlias;

    /** 对象 ID */
    private String objectId;

    /** 对象 ID 兼容值 */
    private String objectIdAlias;

    /** 操作类型 */
    private String operationType;

    /** 操作类型兼容值 */
    private String operationTypeAlias;

    /** 操作状态：success / failed */
    private String status;

    /** 操作状态兼容值 */
    private String statusAlias;

    /** 操作人用户 ID */
    private String operatorId;

    /** 操作人用户 ID 兼容值 */
    private String operatorIdAlias;

    /** 操作人名称 */
    private String operatorName;

    /** 操作人名称兼容值 */
    private String operatorNameAlias;

    /** 操作人模糊值：可匹配 ID 或名称 */
    private String operatorAlias;

    /** 来源：web / api / cli / system */
    private String source;

    /** 来源兼容值 */
    private String sourceAlias;

    /** 关键词：匹配对象名、包名、对象 ID、操作人 ID/名称 */
    private String keyword;

    /** 开始时间 */
    private String from;

    /** 开始时间兼容值 */
    private String fromAlias;

    /** 结束时间 */
    private String to;

    /** 结束时间兼容值 */
    private String toAlias;

    /** 页码 */
    private Long pageNum;

    /** 页码兼容值 */
    private Long pageNumAlias;

    /** 每页条数 */
    private Long pageSize;

    /** 每页条数兼容值 */
    private Long pageSizeAlias;

    /**
     * 绑定 object_type 别名。
     *
     * @param value 查询值
     */
    public void setObject_type(String value) {
        this.objectTypeAlias = value;
    }

    /**
     * 绑定 resource_type 别名。
     *
     * @param value 查询值
     */
    public void setResource_type(String value) {
        this.objectTypeAlias = value;
    }

    /**
     * 绑定 resourceType 别名。
     *
     * @param value 查询值
     */
    public void setResourceType(String value) {
        this.objectTypeAlias = value;
    }

    /**
     * 绑定 object_id 别名。
     *
     * @param value 查询值
     */
    public void setObject_id(String value) {
        this.objectIdAlias = value;
    }

    /**
     * 绑定 operation_type 别名。
     *
     * @param value 查询值
     */
    public void setOperation_type(String value) {
        this.operationTypeAlias = value;
    }

    /**
     * 绑定 action 别名。
     *
     * @param value 查询值
     */
    public void setAction(String value) {
        this.operationTypeAlias = value;
    }

    /**
     * 绑定 result 别名。
     *
     * @param value 查询值
     */
    public void setResult(String value) {
        this.statusAlias = value;
    }

    /**
     * 绑定 operator_id 别名。
     *
     * @param value 查询值
     */
    public void setOperator_id(String value) {
        this.operatorIdAlias = value;
    }

    /**
     * 绑定 operator_name 别名。
     *
     * @param value 查询值
     */
    public void setOperator_name(String value) {
        this.operatorNameAlias = value;
    }

    /**
     * 绑定 operator 别名。
     *
     * @param value 查询值
     */
    public void setOperator(String value) {
        this.operatorAlias = value;
    }

    /**
     * 绑定 channel 别名。
     *
     * @param value 查询值
     */
    public void setChannel(String value) {
        this.sourceAlias = value;
    }

    /**
     * 绑定 startTime 别名。
     *
     * @param value 查询值
     */
    public void setStartTime(String value) {
        this.fromAlias = value;
    }

    /**
     * 绑定 endTime 别名。
     *
     * @param value 查询值
     */
    public void setEndTime(String value) {
        this.toAlias = value;
    }

    /**
     * 绑定 dateFrom 别名。
     *
     * @param value 查询值
     */
    public void setDateFrom(String value) {
        this.fromAlias = value;
    }

    /**
     * 绑定 dateTo 别名。
     *
     * @param value 查询值
     */
    public void setDateTo(String value) {
        this.toAlias = value;
    }

    /**
     * 绑定 date_from_ms 别名。
     *
     * @param value 查询值
     */
    public void setDate_from_ms(String value) {
        this.fromAlias = value;
    }

    /**
     * 绑定 date_to_ms 别名。
     *
     * @param value 查询值
     */
    public void setDate_to_ms(String value) {
        this.toAlias = value;
    }

    /**
     * 绑定 page 别名。
     *
     * @param value 查询值
     */
    public void setPage(Long value) {
        this.pageNumAlias = value;
    }

    /**
     * 绑定 page_size 别名。
     *
     * @param value 查询值
     */
    public void setPage_size(Long value) {
        this.pageSizeAlias = value;
    }

    /**
     * 解析对象类型。
     *
     * @return 对象类型
     */
    public String resolveObjectType() {
        return firstNonBlank(objectType, objectTypeAlias);
    }

    /**
     * 解析对象 ID。
     *
     * @return 对象 ID
     */
    public String resolveObjectId() {
        return firstNonBlank(objectId, objectIdAlias);
    }

    /**
     * 解析操作类型。
     *
     * @return 操作类型
     */
    public String resolveOperationType() {
        return firstNonBlank(operationType, operationTypeAlias);
    }

    /**
     * 解析操作状态。
     *
     * @return 操作状态
     */
    public String resolveStatus() {
        return firstNonBlank(status, statusAlias);
    }

    /**
     * 解析操作人用户 ID。
     *
     * @return 操作人用户 ID
     */
    public String resolveOperatorId() {
        return firstNonBlank(operatorId, operatorIdAlias);
    }

    /**
     * 解析操作人名称。
     *
     * @return 操作人名称
     */
    public String resolveOperatorName() {
        return firstNonBlank(operatorName, operatorNameAlias);
    }

    /**
     * 解析操作人模糊值。
     *
     * @return 操作人模糊值
     */
    public String resolveOperator() {
        return firstNonBlank(operatorAlias, null);
    }

    /**
     * 解析来源。
     *
     * @return 来源
     */
    public String resolveSource() {
        return firstNonBlank(source, sourceAlias);
    }

    /**
     * 解析开始时间。
     *
     * @return 开始时间
     */
    public String resolveFrom() {
        return firstNonBlank(from, fromAlias);
    }

    /**
     * 解析结束时间。
     *
     * @return 结束时间
     */
    public String resolveTo() {
        return firstNonBlank(to, toAlias);
    }

    /**
     * 解析页码。
     *
     * @return 页码
     */
    public Long resolvePageNum() {
        return pageNum != null ? pageNum : pageNumAlias;
    }

    /**
     * 解析每页条数。
     *
     * @return 每页条数
     */
    public Long resolvePageSize() {
        return pageSize != null ? pageSize : pageSizeAlias;
    }

    /**
     * 返回第一个非空白值。
     *
     * @param first  优先值
     * @param second 备用值
     * @return 非空白值；均为空返回 null
     */
    private String firstNonBlank(String first, String second) {
        if (first != null && !first.trim().isEmpty()) {
            return first.trim();
        }
        if (second != null && !second.trim().isEmpty()) {
            return second.trim();
        }
        return null;
    }
}
