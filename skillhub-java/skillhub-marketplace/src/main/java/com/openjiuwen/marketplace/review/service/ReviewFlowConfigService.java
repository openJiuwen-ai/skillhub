package com.openjiuwen.marketplace.review.service;

import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.marketplace.review.model.internal.OperatorInfo;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowDeleteRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowSaveRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowToggleRequest;
import com.openjiuwen.marketplace.review.model.response.ReviewFlowView;

/**
 * 审核流程模板配置服务。
 */
public interface ReviewFlowConfigService {

    /**
     * 分页查询审核流程列表，按流程 ID 聚合节点。
     *
     * @param pageNum  页码
     * @param pageSize 每页条数
     * @param flowName 流程名称模糊搜索关键字，可为空
     * @param enabled  流程启用状态，可为空
     * @return 审核流程分页结果
     */
    PageResult<ReviewFlowView> listFlows(long pageNum, long pageSize, String flowName, Boolean enabled);

    /**
     * 保存审核流程：flowId 为空时新增，否则替换该流程全部节点。
     *
     * @param request  保存请求
     * @param operator 操作人
     * @return true 表示新增成功，false 表示修改成功
     */
    boolean saveFlow(ReviewFlowSaveRequest request, OperatorInfo operator);

    /**
     * 切换整条审核流程的启用状态。
     *
     * @param request  启停请求
     * @param operator 操作人
     */
    void toggleFlow(ReviewFlowToggleRequest request, OperatorInfo operator);

    /**
     * 批量删除审核流程，存在审核中或待审核审核记录时拒绝删除。
     *
     * @param request  删除请求
     * @param operator 操作人
     */
    void deleteFlow(ReviewFlowDeleteRequest request, OperatorInfo operator);
}
