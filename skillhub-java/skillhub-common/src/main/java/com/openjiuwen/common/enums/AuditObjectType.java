package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 审计对象类型。
 */
@Getter
public enum AuditObjectType implements StringCodeEnum {

    ASSET("asset", "资产"),
    GROUP("group", "群组"),
    USER("user", "用户"),
    CONFIG("config", "配置"),
    SCAN("scan", "扫描"),
    REVIEW("review", "审核");

    /** 对外字符串编码 */
    @JsonValue
    private final String code;

    /** 中文展示名 */
    private final String label;

    /**
     * 构造枚举。
     *
     * @param code  对外字符串编码
     * @param label 中文展示名
     */
    AuditObjectType(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /**
     * 按对外字符串编码反序列化。
     *
     * @param code 对外字符串编码
     * @return 枚举常量
     */
    @JsonCreator
    public static AuditObjectType fromCode(String code) {
        return StringCodeEnums.fromCode(AuditObjectType.class, code);
    }
}
