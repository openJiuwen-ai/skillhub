package com.openjiuwen.marketplace.lifecycle;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.openjiuwen.common.enums.Lifecycle;
import com.openjiuwen.common.enums.StringCodeEnum;
import com.openjiuwen.common.enums.StringCodeEnums;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 资产管理动作，仅接受下架、恢复、废弃；草稿发布必须走发布审核流程。 */
@Getter
@RequiredArgsConstructor
public enum AssetLifecycleStatus implements StringCodeEnum {
    OFFLINE("offline", "下架资产", Lifecycle.OFFLINE),
    PUBLISHED("published", "恢复资产", Lifecycle.PUBLISHED),
    DEPRECATED("deprecated", "废弃资产", Lifecycle.DEPRECATED);

    /** 对外动作编码，保持与公共生命周期编码一致。 */
    @JsonValue
    private final String code;
    /** 动作的中文含义。 */
    private final String label;
    /** 写入资产主表的公共生命周期枚举。 */
    private final Lifecycle targetLifecycle;

    /** 未知编码由公共JSON异常处理统一返回400。 */
    @JsonCreator
    public static AssetLifecycleStatus fromCode(String code) {
        return StringCodeEnums.fromCode(AssetLifecycleStatus.class, code);
    }
}
