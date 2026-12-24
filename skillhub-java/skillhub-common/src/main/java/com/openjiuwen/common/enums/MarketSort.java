package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 市场排序白名单：普通列表按更新时间，关键词召回保持相关度，禁止直接传SQL排序表达式。 */
@Getter
@RequiredArgsConstructor
public enum MarketSort implements StringCodeEnum {
    LATEST("latest", "最新更新"),
    RELEVANCE("relevance", "关键词相关度");

    /** 对外编码。 */
    @JsonValue private final String code;
    /** 中文语义。 */
    private final String label;

    /** JSON及公共转换器共用字符串编码。 */
    @JsonCreator public static MarketSort fromCode(String code) { return StringCodeEnums.fromCode(MarketSort.class, code); }
}
