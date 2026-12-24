package com.openjiuwen.marketplace.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.marketplace.entity.MarketReviewFlows;

/**
 * 审核模板步骤；同一 flow_id 按 sort_no 串行调用外部扫描；block_on_fail=1 失败则阻塞且不可强制通过；最后人工确认 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.marketplace.service.impl。
 */
public interface MarketReviewFlowsService extends IService<MarketReviewFlows> {

    /**
     * 按流程维度分页查询审核流程。
     *
     * @param page     分页参数
     * @param flowName 流程名称模糊搜索关键字，可为空
     * @param enabled  流程整体启用状态，可为空
     * @return 流程分页结果
     */
    IPage<MarketReviewFlows> selectFlowPage(Page<MarketReviewFlows> page, String flowName, Integer enabled);
}
