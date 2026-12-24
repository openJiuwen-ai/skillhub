package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 审计操作来源。
 */
@Getter
public enum AuditSource implements StringCodeEnum {

    WEB("web", "页面"),
    API("api", "接口"),
    CLI("cli", "命令行"),
    SYSTEM("system", "系统");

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
    AuditSource(String code, String label) {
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
    public static AuditSource fromCode(String code) {
        return StringCodeEnums.fromCode(AuditSource.class, code);
    }
}
