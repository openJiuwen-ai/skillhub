package com.openjiuwen.marketplace.review.model.response;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 审核详情视图：审核记录、资产摘要、版本摘要、流程节点与扫描记录。
 *
 * @param review    审核记录信息
 * @param asset     资产信息
 * @param version   版本信息
 * @param flowNodes 审核流程节点
 * @param scans     扫描记录
 */
public record ReviewDetailView(ReviewView review, AssetView asset, VersionView version,
                               List<FlowNodeView> flowNodes, List<ReviewScanView> scans) {

    /**
     * 审核记录详情。
     *
     * @param reviewRecordId 审核记录 ID
     * @param status         审核状态中文
     * @param reviewerName   审核人名称
     * @param reviewedAt     审结时间
     * @param rejectReason   驳回原因
     * @param flowId         审核流程 ID
     * @param flowName       审核流程名称
     * @param createTime        提交审核时间
     * @param updateTime        最后更新时间
     * @param builtInScanFailed 内置扫描是否失败，失败时审核记录保持扫描中，等待人工驳回
     */
    public record ReviewView(String reviewRecordId, String status, String reviewerName,
                             String rejectReason, LocalDateTime reviewedAt,
                             String flowId, String flowName, LocalDateTime createTime,
                             LocalDateTime updateTime, boolean builtInScanFailed) {
    }

    /**
     * 资产摘要信息。
     *
     * @param name          资产包名
     * @param displayName   资产显示名称
     * @param assetType     资产类型
     * @param publisherName 发布人名称
     * @param visibility    可见性
     * @param description   资产简介
     */
    public record AssetView(String name, String displayName, String assetType,
                            String publisherName, String visibility, String description) {
    }

    /**
     * 版本摘要信息。
     *
     * @param version          版本号
     * @param changelog        版本说明
     * @param fileSize         包大小
     * @param moderationStatus 版本审核状态
     * @param createTime       版本创建时间
     */
    public record VersionView(String version, String changelog, Long fileSize,
                              String moderationStatus, LocalDateTime createTime) {
    }

    /**
     * 审核流程节点视图。
     *
     * @param flowStepId   流程节点行 ID
     * @param endpointId   扫描服务 ID
     * @param endpointName 扫描服务名称
     * @param sortNo       节点顺序号
     * @param enabled      节点是否启用
     * @param blockOnFail  失败是否阻塞人工审核
     */
    public record FlowNodeView(String flowStepId, String endpointId, String endpointName,
                               int sortNo, boolean enabled, boolean blockOnFail) {
    }
}
