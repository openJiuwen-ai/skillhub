package com.openjiuwen.common.search;

import com.openjiuwen.common.error.*;

/** 内部检索请求；不接受用户ID、角色或对象存储地址。 */
public record SearchQuery(String text, SearchFilter filter) {
    /** 查询有界，省略筛选时采用公开市场范围。 */
    public SearchQuery {
        if (text == null || text.isBlank() || text.length() > 512) throw new BizException(CommonErrorCode.PARAM_INVALID, "检索文本应为1至512字符");
        text = text.strip();
        filter = filter == null ? SearchFilter.publicMarket() : filter;
    }
}
