package com.openjiuwen.common.security;

import com.openjiuwen.common.enums.AssetAccessAction;

import java.util.List;
import java.util.Map;

/** 市场、文件、群组、搜索与下载共用的读取权限和有效版本契约，身份必须来自可信认证上下文。 */
public interface AssetAccessEvaluator {
    /**
     * 判定指定动作及目标版本，拒绝时抛公共 BizException，私有无权限统一 404。
     * @param principal 已验证主体，允许匿名；不能由 HTTP 参数构造用户或角色
     * @param action 本次读取动作
     * @param assetId 资产 ID
     * @param versionId 目标版本 ID，可空；指定版本失败不自动回退
     * @return 本次目标版本、对外有效版本及可执行动作
     */
    AssetAccessDecision decide(ArtifactPrincipal principal, AssetAccessAction action, String assetId, String versionId);

    /**
     * 批量解析默认版本，最多接收公共分页上限数量的候选，按输入顺序返回获准项，不泄露被过滤资源。
     * 此方法供候选回表过滤使用，不代替市场 SQL 分页前的筛选与总数统计。
     * @param principal 已验证主体，允许匿名
     * @param action 本次读取动作
     * @param assetIds 候选资产 ID，重复项去重；空列表不访问数据库
     * @return 按候选顺序排列的获准结果，不包含无权限、缺失或无可用版本的资产
     */
    Map<String, AssetAccessDecision> decideBatch(ArtifactPrincipal principal, AssetAccessAction action, List<String> assetIds);
}
