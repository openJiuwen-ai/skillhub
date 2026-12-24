package com.openjiuwen.common.scheduler;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.openjiuwen.common.enums.StringCodeEnum;
import com.openjiuwen.common.enums.StringCodeEnums;
import lombok.Getter;

/**
 * 定时任务最近一次执行状态。
 */
@Getter
public enum SchedulerTaskState implements StringCodeEnum {

    NEVER("never", "未执行"),
    RUNNING("running", "执行中"),
    SUCCESS("success", "成功"),
    FAILED("failed", "失败"),
    SKIPPED("skipped", "跳过");

    /** 对外字符串编码 */
    @JsonValue
    private final String code;

    /** 中文展示名 */
    private final String label;

    /**
     * 构造状态枚举。
     *
     * @param code  对外字符串编码
     * @param label 中文展示名
     */
    SchedulerTaskState(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /**
     * 按对外字符串编码反序列化。
     *
     * @param code 对外字符串编码
     * @return 状态枚举
     */
    @JsonCreator
    public static SchedulerTaskState fromCode(String code) {
        return StringCodeEnums.fromCode(SchedulerTaskState.class, code);
    }
}
