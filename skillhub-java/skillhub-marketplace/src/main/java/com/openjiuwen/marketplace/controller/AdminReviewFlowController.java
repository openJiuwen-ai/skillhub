package com.openjiuwen.marketplace.controller;

import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.marketplace.review.model.internal.OperatorInfo;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowDeleteRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowSaveRequest;
import com.openjiuwen.marketplace.review.model.request.ReviewFlowToggleRequest;
import com.openjiuwen.marketplace.review.model.response.ReviewFlowView;
import com.openjiuwen.marketplace.review.service.ReviewFlowConfigService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 审核流程配置接口。
 *
 * <p>全部接口仅允许拥有 review_flow.manage 权限的真实用户访问，操作人取自登录主体，
 * 不接受请求参数伪造。</p>
 */
@RestController
@RequestMapping("/admin/review-flows")
@RequirePermission(RolePermissions.REVIEW_FLOW_MANAGE)
public class AdminReviewFlowController {

    private final ReviewFlowConfigService reviewFlowConfigService;

    /**
     * 构造审核流程配置接口。
     *
     * @param reviewFlowConfigService 审核流程配置服务
     */
    public AdminReviewFlowController(ReviewFlowConfigService reviewFlowConfigService) {
        this.reviewFlowConfigService = reviewFlowConfigService;
    }

    /**
     * 分页查询审核流程列表。
     *
     * @param pageNum  页码，默认 1
     * @param pageSize 每页条数，默认 20，最大 100
     * @param flowName 流程名称模糊搜索关键字
     * @param enabled  流程启用状态筛选
     * @return 审核流程分页结果
     */
    @GetMapping
    public Result<PageResult<ReviewFlowView>> listFlows(
            @RequestParam(required = false) Long pageNum,
            @RequestParam(required = false) Long pageSize,
            @RequestParam(required = false) String flowName,
            @RequestParam(required = false) Boolean enabled) {
        long current = PaginationConstants.normalizePageNum(pageNum);
        long size = PaginationConstants.normalizePageSize(pageSize);
        return Result.success(reviewFlowConfigService.listFlows(current, size, flowName, enabled));
    }

    /**
     * 保存审核流程（新增或替换节点）。
     *
     * @param request 保存请求
     * @param httpRequest 当前请求，用于读取登录主体
     * @return true 表示新增成功，false 表示修改成功
     */
    @PostMapping("/save")
    public Result<Boolean> saveFlow(@Valid @RequestBody ReviewFlowSaveRequest request,
                                    HttpServletRequest httpRequest) {
        boolean created = reviewFlowConfigService.saveFlow(request,
                OperatorInfo.from(AccessPrincipalHolder.requireUser(httpRequest)));
        return Result.success(created ? "新增成功" : "修改成功", null);
    }

    /**
     * 启停整条审核流程。
     *
     * @param request 启停请求
     * @param httpRequest 当前请求，用于读取登录主体
     * @return 操作结果
     */
    @PostMapping("/toggle")
    public Result<Void> toggleFlow(@Valid @RequestBody ReviewFlowToggleRequest request,
                                   HttpServletRequest httpRequest) {
        reviewFlowConfigService.toggleFlow(request,
                OperatorInfo.from(AccessPrincipalHolder.requireUser(httpRequest)));
        return Result.success("操作成功", null);
    }

    /**
     * 删除审核流程。
     *
     * @param request 删除请求
     * @param httpRequest 当前请求，用于读取登录主体
     * @return 操作结果
     */
    @PostMapping("/delete")
    public Result<Void> deleteFlow(@Valid @RequestBody ReviewFlowDeleteRequest request,
                                   HttpServletRequest httpRequest) {
        reviewFlowConfigService.deleteFlow(request,
                OperatorInfo.from(AccessPrincipalHolder.requireUser(httpRequest)));
        return Result.success("删除成功", null);
    }
}
