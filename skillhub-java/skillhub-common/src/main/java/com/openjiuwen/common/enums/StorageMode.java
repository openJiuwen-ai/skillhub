package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 资产存储模式。
 */
@Getter
public enum StorageMode implements StringCodeEnum {

    UPLOAD("upload", "上传包"),
    GIT("git", "Git 仓库同步");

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
    StorageMode(String code, String label) {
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
    public static StorageMode fromCode(String code) {
        return StringCodeEnums.fromCode(StorageMode.class, code);
    }
}
