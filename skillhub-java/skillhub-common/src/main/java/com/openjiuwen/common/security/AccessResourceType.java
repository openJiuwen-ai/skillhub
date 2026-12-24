package com.openjiuwen.common.security;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.openjiuwen.common.enums.StringCodeEnum;
import com.openjiuwen.common.enums.StringCodeEnums;
import lombok.Getter;

/**
 * 资源访问判定中的资源类型。
 */
@Getter
public enum AccessResourceType implements StringCodeEnum {

    /** 资产/版本资源，版本通过 resource.versionId 指定，可为空 */
    ASSET("asset", "资产"),

    /** 群组资源；GRANT 动作同时携带 assetId / versionId */
    GROUP("group", "群组");

    /** 对外字符串编码 */
    @JsonValue
    private final String code;

    /** 中文说明 */
    private final String label;

    /**
     * 构造资源类型枚举。
     *
     * @param code  对外字符串编码
     * @param label 中文说明
     */
    AccessResourceType(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /**
     * 按对外字符串编码反序列化。
     *
     * @param code 资源类型编码
     * @return 资源类型枚举
     */
    @JsonCreator
    public static AccessResourceType fromCode(String code) {
        return StringCodeEnums.fromCode(AccessResourceType.class, code);
    }
}
