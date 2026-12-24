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
 * 点赞关系表；取消点赞删除记录，点赞数查询时聚合
 * <p>对应表：market_asset_likes</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_asset_likes")
public class MarketAssetLikes implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 点赞记录 ID，ULID（时间有序字符串） */
    @TableId(value = "like_id", type = IdType.ASSIGN_ID)
    private String likeId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 用户 ID，关联 users.user_id */
    @TableField("user_id")
    private String userId;

    /** 点赞时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
