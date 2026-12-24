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
 * 版本包内文件清单；只存路径与校验值，不存文件内容
 * <p>对应表：market_asset_files</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_asset_files")
public class MarketAssetFiles implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 文件记录 ID，ULID（时间有序字符串） */
    @TableId(value = "file_id", type = IdType.ASSIGN_ID)
    private String fileId;

    /** 版本 ID，关联 market_asset_versions.version_id */
    @TableField("version_id")
    private String versionId;

    /** 包内相对路径，如 SKILL.md、scripts/run.py */
    @TableField("path")
    private String path;

    /** 文件大小，字节 */
    @TableField("file_size")
    private String fileSize;

    /** 单文件 SHA-256，下载校验与秒传判断 */
    @TableField("file_sha256")
    private String fileSha256;

    /** 文件 MIME 类型（内容类型），如 text/markdown */
    @TableField("content_type")
    private String contentType;

    /** 是否为图标文件：1 是 / 0 否；一个版本最多一个图标 */
    @TableField("is_icon")
    private Integer isIcon;

    /** 解析写入时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
