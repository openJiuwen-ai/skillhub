package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 版本审核状态。
 */
@Getter
public enum ModerationStatus implements StringCodeEnum {

    DRAFT("DRAFT", "草稿"),
    PENDING("PENDING", "待审"),
    APPROVED("APPROVED", "通过"),
    REJECTED("REJECTED", "驳回");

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
    ModerationStatus(String code, String label) {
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
    public static ModerationStatus fromCode(String code) {
        return StringCodeEnums.fromCode(ModerationStatus.class, code);
    }
}
