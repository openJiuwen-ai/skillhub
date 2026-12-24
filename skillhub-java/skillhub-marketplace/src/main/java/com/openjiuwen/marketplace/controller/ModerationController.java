package com.openjiuwen.marketplace.controller;

import com.openjiuwen.marketplace.review.model.request.ReviewDecisionRequest;
import com.openjiuwen.marketplace.review.model.response.ReviewDetailView;
import com.openjiuwen.marketplace.review.model.response.ReviewHistoryItemView;
import com.openjiuwen.marketplace.review.model.response.ReviewQueueItemView;
import com.openjiuwen.marketplace.review.model.response.ScanDetailView;
import com.openjiuwen.marketplace.review.model.request.ScanRetryRequest;
import com.openjiuwen.marketplace.review.service.ReviewQueryService;
import com.openjiuwen.marketplace.review.service.ReviewWorkflowService;
import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 审核工作台接口：审核队列、审核详情、扫描详情、失败扫描节点重试与人工审核决策。
 *
 * <p>全部接口仅允许拥有 moderation.review 权限的真实用户访问；群组访问密钥无角色权限，
 * 匿名请求由认证过滤器拦截。</p>
 */
@RestController
@RequestMapping("/moderation")
@RequirePermission(RolePermissions.MODERATION_REVIEW)
public class ModerationController {

    private final ReviewQueryService reviewQueryService;
    private final ReviewWorkflowService reviewWorkflowService;

    /**
     * 构造审核工作台接口。
     *
     * @param reviewQueryService    审核查询服务
     * @param reviewWorkflowService 审核流程执行服务
     */
    public ModerationController(ReviewQueryService reviewQueryService,
                                ReviewWorkflowService reviewWorkflowService) {
        this.reviewQueryService = reviewQueryService;
        this.reviewWorkflowService = reviewWorkflowService;
    }

    /**
     * 分页查询审核队列
     *
     * @param pageNum         页码，默认 1
     * @param pageSize        每页条数，默认 10，最大 100
     * @param assetType       资产类型，可为空
     * @param status          审核状态，可为空
     * @param assetName       资产名称模糊搜索关键字，可为空
     * @param publisherName   发布人模糊搜索关键字，可为空
     * @param submitStartTime 提交开始时间，格式 yyyy-MM-dd HH:mm:ss
     * @param submitEndTime   提交结束时间，格式 yyyy-MM-dd HH:mm:ss
     * @return 审核队列分页结果
     */
    @GetMapping("/reviews")
    public Result<PageResult<ReviewQueueItemView>> listReviewQueue(
            @RequestParam(required = false) Long pageNum,
            @RequestParam(required = false) Long pageSize,
            @RequestParam(required = false) String assetType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String assetName,
            @RequestParam(required = false) String publisherName,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime submitStartTime,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime submitEndTime) {
        long current = PaginationConstants.normalizePageNum(pageNum);
        long size = PaginationConstants.normalizePageSize(pageSize);
        return Result.success(reviewQueryService.listReviewQueue(
                current, size, assetType, status, assetName, publisherName,
                submitStartTime, submitEndTime));
    }

    /**
     * 分页查询审核历史（通过/驳回），数据来自审核历史快照表。
     *
     * @param pageNum           页码，默认 1
     * @param pageSize          每页条数，默认 10，最大 100
     * @param assetType         资产类型，可为空
     * @param status            审核结果，可为空，仅支持通过/驳回
     * @param assetName         资产显示名称关键字，可为空
     * @param publisherName     发布人名称关键字，可为空
     * @param reviewerName      审核人名称关键字，可为空
     * @param submitStartTime   提交开始时间，格式 yyyy-MM-dd HH:mm:ss
     * @param submitEndTime     提交结束时间，格式 yyyy-MM-dd HH:mm:ss
     * @param reviewedStartTime 审结开始时间，格式 yyyy-MM-dd HH:mm:ss
     * @param reviewedEndTime   审结结束时间，格式 yyyy-MM-dd HH:mm:ss
     * @return 审核历史分页结果
     */
    @GetMapping("/reviews/history")
    public Result<PageResult<ReviewHistoryItemView>> listReviewHistory(
            @RequestParam(required = false) Long pageNum,
            @RequestParam(required = false) Long pageSize,
            @RequestParam(required = false) String assetType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String assetName,
            @RequestParam(required = false) String publisherName,
            @RequestParam(required = false) String reviewerName,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime submitStartTime,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime submitEndTime,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime reviewedStartTime,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime reviewedEndTime) {
        long current = PaginationConstants.normalizePageNum(pageNum);
        long size = PaginationConstants.normalizePageSize(pageSize);
        return Result.success(reviewQueryService.listReviewHistory(
                current, size, assetType, status, assetName, publisherName, reviewerName,
                submitStartTime, submitEndTime, reviewedStartTime, reviewedEndTime));
    }

    /**
     * 查询审核详情。
     *
     * @param reviewRecordId 审核记录 ID
     * @return 审核详情
     */
    @GetMapping("/reviews/{reviewRecordId}")
    public Result<ReviewDetailView> getReviewDetail(@PathVariable String reviewRecordId) {
        return Result.success(reviewQueryService.getReviewDetail(reviewRecordId));
    }

    /**
     * 查询扫描详情。
     *
     * @param scanId 扫描记录 ID
     * @return 扫描详情
     */
    @GetMapping("/scans/{scanId}")
    public Result<ScanDetailView> getScanDetail(@PathVariable String scanId) {
        return Result.success(reviewQueryService.getScanDetail(scanId));
    }

    /**
     * 重试失败的扫描节点。
     *
     * @param request 重试请求
     * @return 操作结果
     */
    @PostMapping("/scans/retry")
    public Result<Void> retryScan(@Valid @RequestBody ScanRetryRequest request) {
        reviewWorkflowService.retryFailedNode(request.reviewRecordId(), request.scanId());
        return Result.success("操作成功",null);
    }

    /**
     * 人工审核决策：通过或驳回。
     *
     * @param request 决策请求
     * @return 操作结果
     */
    @PostMapping("/reviews/decide")
    public Result<Void> decideReview(@Valid @RequestBody ReviewDecisionRequest request,
                                     HttpServletRequest httpRequest) {
        String reviewerId = AccessPrincipalHolder.requireUser(httpRequest).getUserId();
        String decision = request.decision().trim().toLowerCase(Locale.ROOT);
        if (ReviewStatus.APPROVED.getCode().equals(decision)) {
            reviewWorkflowService.approve(request.reviewRecordId(), reviewerId);
        } else if (ReviewStatus.REJECTED.getCode().equals(decision)) {
            reviewWorkflowService.reject(request.reviewRecordId(), reviewerId, request.rejectReason());
        } else {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "审核决策仅支持 approved 或 rejected");
        }
        return Result.success();
    }
}
