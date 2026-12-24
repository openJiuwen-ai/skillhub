package com.openjiuwen.common.search;

import com.openjiuwen.common.security.ArtifactPrincipal;

/** 跨模块检索门面契约，实现在资产开放模块，common 不承载召回或权限业务规则。 */
public interface AssetSearchService {
    /** 以已验证主体检索，批量回表过滤后保留融合顺序，并返回降级标记。 */
    AssetSearchResult search(ArtifactPrincipal principal, SearchQuery query);
    /** 公开市场专用召回：双路失败只返回SQL兜底信号，由市场执行完整COUNT及分页，不先截取50条LIKE。 */
    AssetSearchResult searchMarket(SearchQuery query);
}
