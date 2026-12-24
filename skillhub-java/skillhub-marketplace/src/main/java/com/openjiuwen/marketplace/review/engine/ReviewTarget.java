package com.openjiuwen.marketplace.review.engine;

/**
 * 扫描节点执行目标信息，用于渲染扫描服务的请求头与请求体模板。
 *
 * @param assetId   资产 ID
 * @param versionId 版本 ID
 * @param version   版本号
 * @param filePath  版本包存储路径
 * @param assetType 资产类型编码
 */
public record ReviewTarget(String assetId, String versionId, String version, String filePath, String assetType) {
}
