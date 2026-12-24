package com.openjiuwen.marketplace.controller;

import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequirePermission;
import com.openjiuwen.marketplace.review.model.internal.OperatorInfo;
import com.openjiuwen.marketplace.review.model.request.ScanEndpointDeleteRequest;
import com.openjiuwen.marketplace.review.model.request.ScanEndpointSaveRequest;
import com.openjiuwen.marketplace.review.model.response.ScanEndpointView;
import com.openjiuwen.marketplace.review.service.ScanEndpointConfigService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 扫描服务配置接口。
 *
 * <p>全部接口仅允许拥有 system.config 权限的系统管理员访问，操作人取自登录主体。</p>
 */
@RestController
@RequestMapping("/admin/scan-endpoints")
@RequirePermission(RolePermissions.SYSTEM_CONFIG)
public class AdminScanEndpointController {

    private final ScanEndpointConfigService scanEndpointConfigService;

    /**
     * 构造扫描服务配置接口。
     *
     * @param scanEndpointConfigService 扫描服务配置服务
     */
    public AdminScanEndpointController(ScanEndpointConfigService scanEndpointConfigService) {
        this.scanEndpointConfigService = scanEndpointConfigService;
    }

    /**
     * 分页查询扫描服务列表。
     *
     * @param pageNum  页码，默认 1
     * @param pageSize 每页条数，默认 20，最大 100
     * @param name     服务名称模糊搜索关键字
     * @param method   请求方法筛选（GET / POST）
     * @param enabled  启用状态筛选
     * @return 扫描服务分页结果
     */
    @GetMapping
    public Result<PageResult<ScanEndpointView>> listEndpoints(
            @RequestParam(required = false) Long pageNum,
            @RequestParam(required = false) Long pageSize,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String method,
            @RequestParam(required = false) Boolean enabled) {
        long current = PaginationConstants.normalizePageNum(pageNum);
        long size = PaginationConstants.normalizePageSize(pageSize);
        return Result.success(scanEndpointConfigService.listEndpoints(current, size, name, method, enabled));
    }

    /**
     * 保存扫描服务（新增或编辑）。
     *
     * @param request 保存请求
     * @param httpRequest 当前请求，用于读取登录主体
     * @return true 表示新增成功，false 表示修改成功
     */
    @PostMapping("/save")
    public Result<Boolean> saveEndpoint(@Valid @RequestBody ScanEndpointSaveRequest request,
                                        HttpServletRequest httpRequest) {
        boolean created = scanEndpointConfigService.saveEndpoint(request,
                OperatorInfo.from(AccessPrincipalHolder.requireUser(httpRequest)));
        return Result.success(created ? "新增成功" : "修改成功", null);
    }

    /**
     * 删除扫描服务。
     *
     * @param request 删除请求
     * @param httpRequest 当前请求，用于读取登录主体
     * @return 操作结果
     */
    @PostMapping("/delete")
    public Result<Void> deleteEndpoint(@Valid @RequestBody ScanEndpointDeleteRequest request,
                                       HttpServletRequest httpRequest) {
        scanEndpointConfigService.deleteEndpoint(request,
                OperatorInfo.from(AccessPrincipalHolder.requireUser(httpRequest)));
        return Result.success("删除成功", null);
    }
}
