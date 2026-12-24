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
 * 代码扫描记录；扫描规范内置扫描 Skill，表内只记资产/版本/时间/结论
 * <p>对应表：market_asset_scans</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_asset_scans")
public class MarketAssetScans implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 扫描记录 ID，ULID（时间有序字符串） */
    @TableId(value = "scan_id", type = IdType.ASSIGN_ID)
    private String scanId;

    /** 资产 ID，关联 market_assets.asset_id */
    @TableField("asset_id")
    private String assetId;

    /** 版本 ID，关联 market_asset_versions.version_id */
    @TableField("version_id")
    private String versionId;

    /** 审核流程实例 ID（逻辑流程实例标识，无独立表）；手动扫描为空 */
    @TableField("run_id")
    private String runId;

    /** 外部扫描服务 ID，关联 market_scan_endpoints.endpoint_id；空=内置扫描 */
    @TableField("endpoint_id")
    private String endpointId;

    /** 状态：pending 待执行 / running 执行中 / done 完成 / failed 失败 */
    @TableField("status")
    private String status;

    /** 扫描结论：接口文本直接填入 */
    @TableField("verdict")
    private String verdict;

    /** 失败原因 */
    @TableField("error")
    private String error;

    /** 开始时间（北京时间） */
    @TableField("started_at")
    private LocalDateTime startedAt;

    /** 结束时间（北京时间） */
    @TableField("finished_at")
    private LocalDateTime finishedAt;

    /** 记录创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
