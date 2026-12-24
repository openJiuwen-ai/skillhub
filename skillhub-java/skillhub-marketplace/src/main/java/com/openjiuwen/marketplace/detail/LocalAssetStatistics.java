package com.openjiuwen.marketplace.detail;

import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;

/** 本模块拥有的互动及浏览表只读聚合，非新增数据库实体。 */
@Getter
@Setter
public class LocalAssetStatistics {
    /** 点赞关系数。 */
    private long likeCount;
    /** 收藏关系数。 */
    private long starCount;
    /** 评价记录数，同一用户多条均计入。 */
    private long reviewCount;
    /** 原始均分，无评价为空。 */
    private BigDecimal averageScore;
    /** 浏览记录数，不声称为去重访客数。 */
    private long viewCount;
    /** 当前用户是否点赞，匿名为false。 */
    private boolean liked;
    /** 当前用户是否收藏，匿名为false。 */
    private boolean starred;
}
