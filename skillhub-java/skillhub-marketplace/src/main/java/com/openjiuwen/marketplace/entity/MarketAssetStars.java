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
 * 收藏关系表；取消收藏删除记录，收藏数查询时聚合
 * <p>对应表：market_asset_stars</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_asset_stars")
public class MarketAssetStars implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 收藏记录 ID，ULID（时间有序字符串） */
    @TableId(value = "star_id", type = IdType.ASSIGN_ID)
    private String starId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 用户 ID，关联 users.user_id */
    @TableField("user_id")
    private String userId;

    /** 收藏时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
