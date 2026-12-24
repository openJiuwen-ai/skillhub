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
 * 浏览流水；用于浏览趋势与去重计数
 * <p>对应表：view_events</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("view_events")
public class ViewEvents implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 浏览记录 ID，ULID（时间有序字符串） */
    @TableId(value = "view_event_id", type = IdType.ASSIGN_ID)
    private String viewEventId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 浏览者类型：user 用户 / anonymous 匿名 */
    @TableField("viewer_type")
    private String viewerType;

    /** 浏览者用户 ID，关联 users.user_id；viewer_type=anonymous 时为空 */
    @TableField("viewer_id")
    private String viewerId;

    /** 浏览时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
