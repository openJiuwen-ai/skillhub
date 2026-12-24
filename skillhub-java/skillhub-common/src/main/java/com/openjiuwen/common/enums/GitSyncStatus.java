package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * Git 源最近同步状态。
 */
@Getter
public enum GitSyncStatus implements StringCodeEnum {

    SYNCING("syncing", "同步中"),
    SUCCESS("success", "成功"),
    PARTIAL_FAILURE("partial_failure", "部分失败"),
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
    GitSyncStatus(String code, String label) {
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
    public static GitSyncStatus fromCode(String code) {
        return StringCodeEnums.fromCode(GitSyncStatus.class, code);
    }
}
