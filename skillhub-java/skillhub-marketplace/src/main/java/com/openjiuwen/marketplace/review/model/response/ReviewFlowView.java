package com.openjiuwen.marketplace.review.model.response;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 审核流程视图。
 *
 * @param flowId     流程 ID
 * @param flowName   流程名称
 * @param enabled    流程整体启用状态（存在启用节点时为启用）
 * @param nodes      按顺序号排序的节点列表
 * @param createdBy  创建人用户 ID
 * @param createTime 创建时间
 * @param updateBy   最后修改人用户 ID
 * @param updateTime 更新时间
 */
public record ReviewFlowView(String flowId, String flowName, boolean enabled, List<Node> nodes,
                             String createdBy, LocalDateTime createTime,
                             String updateBy, LocalDateTime updateTime) {

    /**
     * 审核流程节点视图。
     *
     * @param flowStepId   节点行 ID
     * @param endpointId   扫描服务 ID
     * @param endpointName 扫描服务名称，服务不存在时为 null
     * @param endpointUrl  扫描服务地址，服务不存在时为 null
     * @param sortNo       节点顺序号
     * @param enabled      节点是否启用
     * @param blockOnFail  失败是否阻塞人工审核
     */
    public record Node(String flowStepId, String endpointId, String endpointName, String endpointUrl, int sortNo,
                       boolean enabled, boolean blockOnFail) {
    }
}
