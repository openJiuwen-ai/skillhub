package com.openjiuwen.governance.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 公开站点配置响应。
 *
 * <p>字段沿用设计中的配置键命名（snake_case），只包含功能开关、登录方式、推荐 TopK、
 * RRF 参数等非敏感配置。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SiteConfigResponse {

    /** 在线体验功能开关 */
    @JsonProperty("playground_enabled")
    private boolean playgroundEnabled;

    /** GitHub 一键标星功能开关 */
    @JsonProperty("github_star_enabled")
    private boolean githubStarEnabled;

    /** 推荐排序功能开关 */
    @JsonProperty("recommender_enabled")
    private boolean recommenderEnabled;

    /** ClawHub 兼容层开关 */
    @JsonProperty("clawhub_compat_enabled")
    private boolean clawhubCompatEnabled;

    /** GitCode 登录开关 */
    @JsonProperty("gitcode_oauth_enabled")
    private boolean gitcodeOauthEnabled;

    /** GitHub 登录开关 */
    @JsonProperty("github_oauth_enabled")
    private boolean githubOauthEnabled;

    /** AgentOS 登录开关 */
    @JsonProperty("agentos_oauth_enabled")
    private boolean agentosOauthEnabled;

    /** 首页推荐召回上限 */
    @JsonProperty("rec_list_top_k")
    private int recListTopK;

    /** 热门榜取数上限 */
    @JsonProperty("hot_list_top_k")
    private int hotListTopK;

    /** RRF 融合常数 k */
    @JsonProperty("retrieval_rrf_k")
    private int retrievalRrfK;

    /** RRF 融合 BM25 权重 */
    @JsonProperty("retrieval_rrf_bm25_weight")
    private double retrievalRrfBm25Weight;

    /** RRF 融合向量权重（自动计算） */
    @JsonProperty("retrieval_rrf_vector_weight")
    private double retrievalRrfVectorWeight;
}
