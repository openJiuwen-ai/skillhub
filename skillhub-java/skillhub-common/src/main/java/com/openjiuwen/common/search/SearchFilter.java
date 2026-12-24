package com.openjiuwen.common.search;

import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.Visibility;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;

/** 召回筛选契约；索引标量仅用于缩小候选范围，最终仍由数据库判权。 */
public record SearchFilter(AssetType assetType, Visibility visibility, String categoryId) {
    /** 分类ID沿用共享实体长度，不接受空字符串。 */
    public SearchFilter {
        if (categoryId != null && (categoryId.isBlank() || categoryId.length() > 50)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "分类ID不合法");
        }
    }
    /** 市场查询默认仅召回公开资产。 */
    public static SearchFilter publicMarket() { return new SearchFilter(null, Visibility.PUBLIC, null); }
}
