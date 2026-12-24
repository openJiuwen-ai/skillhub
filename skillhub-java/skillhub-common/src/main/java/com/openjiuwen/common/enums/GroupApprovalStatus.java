package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 群组资产上传审批状态。
 */
@Getter
public enum GroupApprovalStatus implements StringCodeEnum {

    PENDING("pending", "待群主审批"),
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
    GroupApprovalStatus(String code, String label) {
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
    public static GroupApprovalStatus fromCode(String code) {
        return StringCodeEnums.fromCode(GroupApprovalStatus.class, code);
    }
}
