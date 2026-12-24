package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 检索索引重建模式。
 */
@Getter
public enum SearchIndexRebuildMode implements StringCodeEnum {

    INCREMENTAL("incremental", "增量重建"),
    FULL("full", "全量重建");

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
    SearchIndexRebuildMode(String code, String label) {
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
    public static SearchIndexRebuildMode fromCode(String code) {
        return StringCodeEnums.fromCode(SearchIndexRebuildMode.class, code);
    }
}
