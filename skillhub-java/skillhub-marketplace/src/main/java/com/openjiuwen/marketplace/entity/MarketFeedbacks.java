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
 * 用户反馈表；问题描述 + 作者回复，不存模型/推理参数
 * <p>对应表：market_feedbacks</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_feedbacks")
public class MarketFeedbacks implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 反馈 ID，ULID（时间有序字符串） */
    @TableId(value = "feedback_id", type = IdType.ASSIGN_ID)
    private String feedbackId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 关联版本号 */
    @TableField("version")
    private String version;

    /** 提交人用户 ID，关联 users.user_id */
    @TableField("user_id")
    private String userId;

    /** 提交人名称快照 */
    @TableField("user_name")
    private String userName;

    /** 严重程度：high 高 / normal 一般 / low 低 */
    @TableField("severity")
    private String severity;

    /** 问题描述，含输入/期望/实际现象，最多 4000 字 */
    @TableField("description")
    private String description;

    /** 截图对象存储 key 数组，最多 3 张 */
    @TableField("images")
    private String images;

    /** 处理状态：open 待处理 / resolved 已答复 */
    @TableField("status")
    private String status;

    /** 作者回复 */
    @TableField("reply")
    private String reply;

    /** 回复人用户 ID，关联 users.user_id */
    @TableField("reply_by")
    private String replyBy;

    /** 回复时间（北京时间） */
    @TableField("reply_at")
    private LocalDateTime replyAt;

    /** 标记已答复时间（北京时间） */
    @TableField("resolved_at")
    private LocalDateTime resolvedAt;

    /** 提交时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

    /** 更新时间（北京时间） */
    @TableField("update_time")
    private LocalDateTime updateTime;

}
