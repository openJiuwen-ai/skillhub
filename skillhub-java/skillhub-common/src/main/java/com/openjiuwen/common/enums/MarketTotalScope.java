package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 分页total的统计范围，明确区分数据库完整匹配与本次有限召回窗口。 */
@Getter
@RequiredArgsConstructor
public enum MarketTotalScope implements StringCodeEnum {
    DATABASE("database", "数据库全部匹配"),
    CANDIDATES("candidates", "本次召回过滤结果");

    /** 对外编码。 */
    @JsonValue private final String code;
    /** 中文语义。 */
    private final String label;

    /** 对外枚举统一通过字符串编码读取。 */
    @JsonCreator public static MarketTotalScope fromCode(String code) { return StringCodeEnums.fromCode(MarketTotalScope.class, code); }
}
