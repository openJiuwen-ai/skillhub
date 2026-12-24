package com.openjiuwen.marketplace.review.service;

import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.marketplace.review.model.internal.OperatorInfo;
import com.openjiuwen.marketplace.review.model.request.ScanEndpointDeleteRequest;
import com.openjiuwen.marketplace.review.model.request.ScanEndpointSaveRequest;
import com.openjiuwen.marketplace.review.model.response.ScanEndpointView;

/**
 * 扫描服务接入配置服务。
 */
public interface ScanEndpointConfigService {

    /**
     * 分页查询扫描服务列表，敏感请求头脱敏输出。
     *
     * @param pageNum  页码
     * @param pageSize 每页条数
     * @param name     服务名称模糊搜索关键字，可为空
     * @param method   请求方法筛选（GET / POST），可为空
     * @param enabled  启用状态筛选，可为空
     * @return 扫描服务分页结果
     */
    PageResult<ScanEndpointView> listEndpoints(long pageNum, long pageSize, String name, String method, Boolean enabled);

    /**
     * 保存扫描服务：id 为空时新增，否则编辑。
     *
     * @param request  保存请求
     * @param operator 操作人
     * @return true 表示新增成功，false 表示修改成功
     */
    boolean saveEndpoint(ScanEndpointSaveRequest request, OperatorInfo operator);

    /**
     * 批量删除扫描服务，被审核流程节点引用时拒绝删除。
     *
     * @param request  删除请求
     * @param operator 操作人
     */
    void deleteEndpoint(ScanEndpointDeleteRequest request, OperatorInfo operator);
}
