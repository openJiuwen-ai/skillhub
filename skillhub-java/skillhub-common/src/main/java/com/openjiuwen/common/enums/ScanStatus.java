package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 外部扫描状态。
 */
@Getter
public enum ScanStatus implements StringCodeEnum {

    PENDING("pending", "待执行"),
    RUNNING("running", "执行中"),
    DONE("done", "完成"),
    FAILED("failed", "失败");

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
    ScanStatus(String code, String label) {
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
    public static ScanStatus fromCode(String code) {
        return StringCodeEnums.fromCode(ScanStatus.class, code);
    }
}
