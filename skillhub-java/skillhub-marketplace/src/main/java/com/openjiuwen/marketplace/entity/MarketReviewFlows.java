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
 * 审核模板步骤；同一 flow_id 按 sort_no 串行调用外部扫描；block_on_fail=1 失败则阻塞且不可强制通过；最后人工确认
 * <p>对应表：market_review_flows</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("market_review_flows")
public class MarketReviewFlows implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 步骤行 ID，ULID（时间有序字符串） */
    @TableId(value = "flow_step_id", type = IdType.ASSIGN_ID)
    private String flowStepId;

    /** 模板分组 ID，同一模板多行共用（逻辑关联字段，对应 market_review_flows.flow_id） */
    @TableField("flow_id")
    private String flowId;

    /** 模板名，同一 flow_id 的值相同 */
    @TableField("flow_name")
    private String flowName;

    /** 外部扫描服务 ID，关联 market_scan_endpoints.endpoint_id */
    @TableField("endpoint_id")
    private String endpointId;

    /** 排序号，1、2、3… 按此顺序串行调用 */
    @TableField("sort_no")
    private Integer sortNo;

    /** 模板启用：1 启用 / 0 停用 */
    @TableField("enabled")
    private Integer enabled;

    /** 失败是否阻塞：1 阻塞不可强制通过 / 0 继续后续节点 */
    @TableField("block_on_fail")
    private Integer blockOnFail;

    /** 创建人用户 ID，关联 users.user_id（系统管理员） */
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
