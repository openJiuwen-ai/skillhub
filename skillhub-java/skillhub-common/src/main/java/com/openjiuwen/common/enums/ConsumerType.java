package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 下载消费类型。
 */
@Getter
public enum ConsumerType implements StringCodeEnum {

    USER("user", "用户"),
    APP("app", "应用"),
    AGENT("agent", "智能体"),
    ANONYMOUS("anonymous", "匿名");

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
    ConsumerType(String code, String label) {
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
    public static ConsumerType fromCode(String code) {
        return StringCodeEnums.fromCode(ConsumerType.class, code);
    }
}
