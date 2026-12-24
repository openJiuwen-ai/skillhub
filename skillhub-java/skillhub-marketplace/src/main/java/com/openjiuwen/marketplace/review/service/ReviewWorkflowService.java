package com.openjiuwen.marketplace.review.service;

import com.openjiuwen.marketplace.entity.MarketReviewRecords;
import com.openjiuwen.marketplace.review.engine.ReviewSubmitCommand;

/**
 * 审核流程状态机与扫描节点执行器，供资产上传送审与审核操作共用。
 */
public interface ReviewWorkflowService {

    /**
     * 送审：登记审核记录，按流程节点顺序串行执行扫描；全部完成后进入人工审核。
     *
     * @param command 送审命令
     * @return 送审后的审核记录
     */
    MarketReviewRecords submit(ReviewSubmitCommand command);

    /**
     * 重试失败的外部扫描节点，并继续执行后续待执行节点，刷新审核记录状态；
     * 内置代码扫描失败不可重试。
     *
     * @param reviewId 审核记录 ID
     * @param scanId   失败扫描记录 ID
     */
    void retryFailedNode(String reviewId, String scanId);

    /**
     * 人工审核通过，更新审核记录与版本审核状态。
     *
     * @param reviewId   审核记录 ID
     * @param reviewerId 审核人用户 ID
     */
    void approve(String reviewId, String reviewerId);

    /**
     * 人工审核驳回，必须填写驳回原因，更新审核记录与版本审核状态；
     * 内置代码扫描失败时也允许审核员从扫描中状态手工驳回并留痕。
     *
     * @param reviewId     审核记录 ID
     * @param reviewerId   审核人用户 ID
     * @param rejectReason 驳回原因
     */
    void reject(String reviewId, String reviewerId, String rejectReason);

    /**
     * 投递指定已有审核记录的异步扫描任务，供上传提交后监听器及定时补偿共用；不新建审核记录。
     *
     * @param reviewId 审核记录 ID
     */
    void dispatchPendingScan(String reviewId);
}
