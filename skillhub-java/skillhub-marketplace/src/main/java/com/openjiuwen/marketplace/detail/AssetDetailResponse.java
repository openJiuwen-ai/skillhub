package com.openjiuwen.marketplace.detail;

import com.openjiuwen.common.enums.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 详情安全响应；对外有效版本与管理展示版本明确区分，不序列化持久化实体。
 * @param asset 资产基础展示字段
 * @param displayVersion 当前获准查看的版本，管理查看可为非公开状态
 * @param effectiveVersion 对外有效版本，没有时为空
 * @param permissions 当前目标版本读取能力，不表示对象存储已检查
 * @param statistics 当前保留业务记录聚合
 * @param currentUser 可信登录用户的交互状态，匿名不伪造身份
 */
public record AssetDetailResponse(AssetInfo asset, AssetVersionView displayVersion, AssetVersionView effectiveVersion,
        ReadPermissions permissions, Statistics statistics, CurrentUser currentUser) {
    /** 基础展示信息沿用当前资产元数据快照；不含manifest配置正文、对象Key或用户邮箱。 */
    public record AssetInfo(String assetId, String name, String displayName, String description, AssetType assetType,
            String categoryId, String categoryName, List<String> tags, String publisherId, String publisherName,
            Visibility visibility, Lifecycle lifecycle, LocalDateTime createTime, LocalDateTime updateTime) {
        /** 标签不可由响应使用方修改。 */
        public AssetInfo { tags = List.copyOf(tags); }
    }
    /** 公共读取判定结果的安全投影；在线体验按V3.1恒为false。 */
    public record ReadPermissions(boolean canDownload, boolean canListFiles, boolean canPreview,
                                  boolean canViewAllVersions, boolean canPlayground) { }
    /** 计数按独立表聚合；浏览为记录数PV，下载为保留流水请求数，无评价均分为空。 */
    public record Statistics(long likeCount, long starCount, long reviewCount, BigDecimal averageScore,
                             long downloadCount, long viewCount) { }
    /** 仅可信用户身份才查询个人关系，hasDownloaded受下载流水保留期限制。 */
    public record CurrentUser(boolean loggedIn, boolean liked, boolean starred, boolean hasDownloaded) { }
}
