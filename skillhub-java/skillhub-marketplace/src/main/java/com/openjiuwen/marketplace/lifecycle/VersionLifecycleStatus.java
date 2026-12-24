package com.openjiuwen.marketplace.lifecycle;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.openjiuwen.common.enums.*;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 版本管理请求动作；published是恢复动作，对应数据库success，不能按资产生命周期直接落库。 */
@Getter
@RequiredArgsConstructor
public enum VersionLifecycleStatus implements StringCodeEnum {
    OFFLINE("offline", "下架版本"),
    PUBLISHED("published", "恢复版本");

    /** 对外请求编码，仅允许文档约定的两个动作。 */
    @JsonValue
    private final String code;

    /** 动作中文说明，沿用公共字符串枚举契约。 */
    private final String label;

    /** 按公共枚举转换约定解析，未知动作由公共异常处理返回400。 */
    @JsonCreator
    public static VersionLifecycleStatus fromCode(String code) {
        return StringCodeEnums.fromCode(VersionLifecycleStatus.class, code);
    }

    /** 映射为版本发布结果，不改变版本审核状态或资产生命周期。 */
    public PublishResult targetResult() {
        return this == OFFLINE ? PublishResult.OFFLINE : PublishResult.SUCCESS;
    }
}
