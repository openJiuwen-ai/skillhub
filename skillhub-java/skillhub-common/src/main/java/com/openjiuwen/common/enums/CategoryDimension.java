package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 分类维度。
 */
@Getter
public enum CategoryDimension implements StringCodeEnum {

    DOMAIN("domain", "业务领域"),
    SCENE("scene", "使用场景"),
    CAPABILITY("capability", "能力类型");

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
    CategoryDimension(String code, String label) {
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
    public static CategoryDimension fromCode(String code) {
        return StringCodeEnums.fromCode(CategoryDimension.class, code);
    }
}
