package com.openjiuwen.marketplace.market;

import com.openjiuwen.common.enums.MarketTotalScope;
import com.openjiuwen.common.result.PageResult;
import lombok.Getter;
import java.util.List;

/** 复用公共分页结构，仅补充检索降级标识及资产total口径。 */
@Getter
public class MarketAssetPage extends PageResult<MarketAssetCard> {
    private static final long serialVersionUID = 1L;
    /** 单路失败或SQL兜底为true；普通无关键词数据库列表为false。 */
    private final boolean degraded;
    /** database为完整SQL匹配；candidates为本次Top50过滤结果。 */
    private final MarketTotalScope totalScope;
    /** 创建列表分页回执，total采用实际查询口径，不使用当前页条数冒充。 */
    public MarketAssetPage(List<MarketAssetCard> records, long total, long pageNum, long pageSize,
                           boolean degraded, MarketTotalScope totalScope) {
        super(records, total, pageNum, pageSize);
        this.degraded = degraded; this.totalScope = totalScope;
    }
}
