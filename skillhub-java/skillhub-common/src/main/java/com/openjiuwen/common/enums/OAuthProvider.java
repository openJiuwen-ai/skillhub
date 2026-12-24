package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 第三方登录来源。
 */
@Getter
public enum OAuthProvider implements StringCodeEnum {

    GITCODE("gitcode", "GitCode"),
    GITHUB("github", "GitHub"),
    AGENTOS("agentos", "AgentOS");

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
    OAuthProvider(String code, String label) {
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
    public static OAuthProvider fromCode(String code) {
        return StringCodeEnums.fromCode(OAuthProvider.class, code);
    }
}
