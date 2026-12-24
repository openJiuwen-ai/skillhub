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
 * 外部扫描/能力服务配置；以请求头+请求体模板调用外部服务，审核流程节点引用
 * <p>对应表：market_scan_endpoints</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_scan_endpoints")
public class MarketScanEndpoints implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 扫描服务 ID，ULID（时间有序字符串） */
    @TableId(value = "endpoint_id", type = IdType.ASSIGN_ID)
    private String endpointId;

    /** 服务名称 */
    @TableField("name")
    private String name;

    /** 请求方法：GET / POST */
    @TableField("method")
    private String method;

    /** 扫描 API 地址（仅 HTTPS） */
    @TableField("url")
    private String url;

    /** 请求头模板，JSON 编码；鉴权直接明文写在这里，如 `{"Authorization":"Bearer sk-xxx"}`，${asset_id} 等占位符发送时替换 */
    @TableField("headers_json")
    private String headersJson;

    /** 请求体模板，JSON 编码，支持 ${version_id}、${file_path} 等占位符 */
    @TableField("body_template")
    private String bodyTemplate;

    /** 单次提交/等待超时，秒 */
    @TableField("timeout_sec")
    private Integer timeoutSec;

    /** 失败重试次数 */
    @TableField("retry_times")
    private Integer retryTimes;

    /** 是否启用：1 启用 / 0 禁用 */
    @TableField("enabled")
    private Integer enabled;

    /** 创建人用户 ID，关联 users.user_id */
    @TableField("created_by")
    private String createdBy;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

    /** 最后修改人用户 ID，关联 users.user_id（系统管理员） */
    @TableField("update_by")
    private String updateBy;

    /** 更新时间（北京时间） */
    @TableField("update_time")
    private LocalDateTime updateTime;

}
