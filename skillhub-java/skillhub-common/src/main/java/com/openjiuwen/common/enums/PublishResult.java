package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 版本发布结果。
 */
@Getter
public enum PublishResult implements StringCodeEnum {

    PENDING("pending", "处理中"),
    SUCCESS("success", "成功"),
    FAILED("failed", "失败"),
    OFFLINE("offline", "该版本已下架");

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
    PublishResult(String code, String label) {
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
    public static PublishResult fromCode(String code) {
        return StringCodeEnums.fromCode(PublishResult.class, code);
    }
}
