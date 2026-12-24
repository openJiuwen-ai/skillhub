package com.openjiuwen.governance.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 站点配置默认值与环境变量绑定。
 *
 * <p>读取优先级：{@code site_config} 表 > 本配置（环境变量） > 代码默认值。
 * 对应环境变量前缀为 {@code SKILLHUB_SITE_*}；OAuth 登录方式由 {@code skillhub.oauth.*.enabled}
 * 环境配置回退读取。
 */
@Data
@Component
@ConfigurationProperties(prefix = "skillhub.site")
public class SiteConfigProperties {

    /** 在线体验功能开关 */
    private boolean playgroundEnabled = false;

    /** GitHub 一键标星功能开关 */
    private boolean githubStarEnabled = false;

    /** 推荐排序功能开关 */
    private boolean recommenderEnabled = false;

    /** ClawHub 兼容层开关 */
    private boolean clawhubCompatEnabled = true;

    /** 首页推荐召回上限 */
    private int recListTopK = 50;

    /** 热门榜取数上限 */
    private int hotListTopK = 100;

    /** RRF 融合常数 k */
    private int retrievalRrfK = 60;

    /** RRF 融合 BM25 权重；向量权重自动为 1 - 该值 */
    private double retrievalRrfBm25Weight = 0.5;
}
