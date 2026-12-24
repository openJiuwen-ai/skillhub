package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 审核登记状态。
 */
@Getter
public enum ReviewStatus implements StringCodeEnum {

    SCANNING("scanning", "扫描中"),
    PENDING("pending", "待审核"),
    APPROVED("approved", "通过"),
    REJECTED("rejected", "驳回");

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
    ReviewStatus(String code, String label) {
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
    public static ReviewStatus fromCode(String code) {
        return StringCodeEnums.fromCode(ReviewStatus.class, code);
    }
}
