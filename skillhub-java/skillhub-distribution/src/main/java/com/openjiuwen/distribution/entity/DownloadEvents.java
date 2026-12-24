package com.openjiuwen.distribution.entity;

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
 * 下载流水；保留 13 个月，用于统计与对账
 * <p>对应表：download_events</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("download_events")
public class DownloadEvents implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 下载记录 ID，ULID（时间有序字符串） */
    @TableId(value = "download_event_id", type = IdType.ASSIGN_ID)
    private String downloadEventId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 版本 ID，关联 market_asset_versions.version_id */
    @TableField("version_id")
    private String versionId;

    /** 消费类型：user 用户 / app 应用 / agent 智能体 / anonymous 匿名 */
    @TableField("consumer_type")
    private String consumerType;

    /** 消费者 ID；consumer_type=user 时关联 users.user_id；群组密钥场景为用户 ID */
    @TableField("consumer_id")
    private String consumerId;

    /** 来源：web 页面 / api 接口 / cli 命令行 */
    @TableField("source")
    private String source;

    /** 客户端 IP */
    @TableField("ip")
    private String ip;

    /** 下载耗时，毫秒 */
    @TableField("duration_ms")
    private Integer durationMs;

    /** 下载时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
