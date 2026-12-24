package com.openjiuwen.common.security;

/**
 * 资源级访问判定统一入口。
 *
 * <p>各业务域不得自行编写授权 if 判断，统一调用 {@link #decide}。判定顺序遵循详细设计：
 * <ol>
 *     <li>参数及动作/资源组合校验（非法 400）；</li>
 *     <li>主体/凭据有效性（匿名执行管理/审核/授权 401，群组密钥执行管理/审核/授权 403，PLAYGROUND 恒拒绝）；</li>
 *     <li>资源存在性（不存在 404，不泄露）；</li>
 *     <li>MANAGE：资产作者 / 系统管理员 / 群主（不满足 403）；</li>
 *     <li>生命周期：offline / deprecated（410；作者可 VIEW，不可 DOWNLOAD）；</li>
 *     <li>版本：无已过审版本（仅作者/管理员）；</li>
 *     <li>关系：公开 → 群组成员 → 群组密钥授权；</li>
 *     <li>默认拒绝（403 / 404）。</li>
 * </ol>
 */
public interface AccessEvaluator {

    /**
     * 判定主体对资源执行动作是否允许。
     *
     * @param principal 访问主体；为空按匿名主体处理
     * @param action    访问动作
     * @param resource  资源引用
     * @return 判定结果
     */
    AccessDecision decide(AccessPrincipal principal, AccessAction action, AccessResource resource);
}
