package com.openjiuwen.marketplace.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 评价表；一人多条、不可修改；均分与评价条数查询时聚合
 * <p>对应表：market_reviews</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_reviews")
public class MarketReviews implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 评价 ID，ULID（时间有序字符串） */
    @TableId(value = "review_id", type = IdType.ASSIGN_ID)
    private String reviewId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 评价人用户 ID，关联 users.user_id */
    @TableField("user_id")
    private String userId;

    /** 评价人名称快照，避免联表 */
    @TableField("user_name")
    private String userName;

    /** 评分，1-5 星 */
    @TableField("score")
    private Integer score;

    /** 文字评价，最多 500 字 */
    @TableField("content")
    private String content;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

    /** 更新时间（北京时间） */
    @TableField("update_time")
    private LocalDateTime updateTime;

}
