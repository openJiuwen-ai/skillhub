package com.openjiuwen.marketplace.review.engine;

/**
 * 送审命令。
 *
 * @param assetId   资产 ID
 * @param versionId 版本 ID
 * @param flowId    审核流程 ID，可为空；为空时不执行外部扫描节点，直接进入人工审核
 */
public record ReviewSubmitCommand(String assetId, String versionId, String flowId) {
}
