package com.openjiuwen.marketplace.validation;

import java.util.List;

/** 专家团外部引用检查边界，只读现有资产，不承担发布或审核职责。 */
public interface AssetReferenceChecker {
    /** 校验当前发布者可使用的资产名，agents 引用专家，skills 引用技能。 */
    void check(String publisherId, List<String> agents, List<String> skills);
}
