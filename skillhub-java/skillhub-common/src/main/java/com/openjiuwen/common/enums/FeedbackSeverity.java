package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 反馈严重程度。
 */
@Getter
public enum FeedbackSeverity implements StringCodeEnum {

    HIGH("high", "高"),
    NORMAL("normal", "一般"),
    LOW("low", "低");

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
    FeedbackSeverity(String code, String label) {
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
    public static FeedbackSeverity fromCode(String code) {
        return StringCodeEnums.fromCode(FeedbackSeverity.class, code);
    }
}
