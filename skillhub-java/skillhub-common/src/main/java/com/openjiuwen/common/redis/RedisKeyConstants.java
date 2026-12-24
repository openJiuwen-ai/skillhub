package com.openjiuwen.common.redis;

/**
 * Redis key 完整前缀常量。
 *
 * <p>参考 jgk_ai-scenario 的做法：常量直接保存完整前缀，不再拆全局前缀、分隔符、模块段再用工具拼接。
 * 统一保留 {@code skillhub:} 根前缀用于项目隔离；动态 key 直接在完整前缀后拼接业务标识。
 * 业务代码不得在常量类之外手拼完整 key。
 */
public final class RedisKeyConstants {

    /** 下载请求限流完整前缀，后接主体及来源IP的摘要。 */
    public static final String RATE_ARTIFACT_PREFIX = "skillhub:rate:artifact:";

    /** 当前已发布索引快照的完整 key。 */
    public static final String SEARCH_INDEX_CURRENT = "skillhub:search:index:current";

    /** 索引快照热加载通知的完整频道名。 */
    public static final String SEARCH_INDEX_RELOAD_TOPIC = "skillhub:search:index:reload";

    /** 索引变更补偿队列的完整 key。 */
    public static final String SEARCH_INDEX_PENDING = "skillhub:search:index:pending";

    /** 对象延迟删除队列的完整 key，保留既有队列名称以继续消费已登记任务。 */
    public static final String STORAGE_DELETIONS = "skillhub:common:storage:deletions";

    /** 对象删除保护期完整前缀，后接对象路径摘要。 */
    public static final String STORAGE_HOLD_PREFIX = "skillhub:common:storage:hold:";

    /** 对象删除互斥锁完整前缀，后接对象路径摘要。 */
    public static final String LOCK_STORAGE_DELETE_PREFIX = "skillhub:lock:storage-delete-";

    /** 过期草稿清理全局锁完整 key。 */
    public static final String LOCK_DRAFT_CLEANUP = "skillhub:lock:draft-cleanup";

    /** 资产标识写锁完整前缀，后接全局包名。 */
    public static final String LOCK_ASSET_IDENTIFIER_PREFIX = "skillhub:lock:asset-identifier:";

    /** 传给ShedLock的索引构建锁完整前缀，环境及任务名仍由原提供者追加。 */
    public static final String LOCK_SEARCH_INDEX = "skillhub:lock:search-index";

    /** 审核扫描补偿定时任务全局锁完整 key */
    public static final String LOCK_REVIEW_SCAN_RECOVERY = "skillhub:lock:review-scan-recovery";

    /** 单个审核记录扫描互斥锁完整前缀 */
    public static final String LOCK_REVIEW_SCAN_PREFIX = "skillhub:lock:review-scan-";

    /** 送审登记与审核配置变更互斥锁完整 key，避免配置修改与送审并发交错 */
    public static final String LOCK_REVIEW_WRITE = "skillhub:lock:review-write";

    /** 群组域：成员、ACL、邀请 */
    public static final String MODULE_GROUP = "group";

    /** 资产域 */
    public static final String MODULE_ASSET = "asset";

    /** 审核域 */
    public static final String MODULE_REVIEW = "review";

    /** 搜索域 */
    public static final String MODULE_SEARCH = "search";

    /** Git 源域 */
    public static final String MODULE_GIT = "git";

    /** 站点配置域 */
    public static final String MODULE_SITE = "site";

    /** 运营治理域：审计、通知、统计与任务 */
    public static final String MODULE_GOVERNANCE = "governance";

    /** 限流域 */
    public static final String MODULE_RATE = "rate";

    /** 通用 */
    public static final String MODULE_COMMON = "common";

    /** 分布式锁 */
    public static final String MODULE_LOCK = "lock";
    /** 单条审核记录人工决策/重试互斥锁完整前缀 */
    public static final String LOCK_REVIEW_OPERATION_PREFIX = "skillhub:lock:review-operation-";

    /** 认证令牌缓存完整前缀，后接令牌 SHA-256 十六进制摘要 */
    public static final String AUTH_TOKEN_PREFIX = "skillhub:auth:token:";

    /** OAuth state 完整前缀，后接 {provider}:{state} */
    public static final String AUTH_OAUTH_STATE_PREFIX = "skillhub:auth:oauth:state:";

    /** OAuth 会话完整前缀，后接 {provider}:{session} */
    public static final String AUTH_OAUTH_SESSION_PREFIX = "skillhub:auth:oauth:session:";

    /** 通知事件接收人去重完整前缀，后接 {eventId}:{receiverId} */
    public static final String GOVERNANCE_NOTIFICATION_DEDUP_PREFIX = "skillhub:governance:notification:dedup:";

    /** 下载统计聚合快照完整 key */
    public static final String GOVERNANCE_DOWNLOAD_STATS_SNAPSHOT = "skillhub:governance:stats:download-snapshot";

    /** 工具类禁止实例化。 */
    private RedisKeyConstants() {
    }
}
