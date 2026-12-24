package com.openjiuwen.iam.service;

import com.openjiuwen.iam.dto.OAuthSessionResponse;
import com.openjiuwen.iam.oauth.OAuthStateRecord;
import com.openjiuwen.common.enums.OAuthProvider;
import com.openjiuwen.common.error.BizException;

/**
 * OAuth 授权登录业务编排。
 *
 * <p>覆盖授权跳转（生成并保存 state、拼装 GitCode/GitHub/AgentOS 授权地址）、
 * 登录回调（校验 state、换第三方令牌、拉取用户资料、注册/更新用户、签发站内令牌）与一次性会话换取。
 */
public interface OAuthLoginService {

    /**
     * 生成并保存 state，拼装厂商授权地址。
     *
     * <p>同时校验可选的 {@code redirect_to}：仅允许 http + 回环地址（127.0.0.1 / ::1），
     * 非法值直接抛参数校验异常；未提供时不写入 state 记录，回调后回退默认前端 /login。
     *
     * @param provider   登录来源
     * @param redirectTo 本地客户端回跳地址，可为空
     * @return 厂商授权页完整地址（含 state、回调地址等参数）
     */
    String buildAuthorizationUrl(OAuthProvider provider, String redirectTo);

    /**
     * 构造授权入口失败时回跳前端登录页的地址。
     *
     * <p>与回调失败保持一致：错误信息通过 {@code oauth_error}、{@code oauth_status}、
     * {@code oauth_error_code} 带回前端，避免浏览器停留在原始 JSON 错误响应。
     * {@code redirect_to} 仅在通过回环地址校验时沿用，否则回退前端 {@code /login}。
     *
     * @param provider   登录来源
     * @param redirectTo 本地客户端回跳地址，可为空或非法
     * @param error      入口失败原因
     * @return 前端回跳地址
     */
    String buildStartErrorRedirect(OAuthProvider provider, String redirectTo, BizException error);

    /**
     * 处理 OAuth 登录回调，并返回浏览器应跳转的前端地址。
     *
     * <p>成功时跳转地址携带一次性 {@code oauth_session} 与 {@code oauth_provider}；
     * 失败时携带 {@code oauth_error}、{@code oauth_status}、{@code oauth_error_code}，
     * 回跳目标优先使用 /start 时校验并保存在 state 记录中的 redirect_to，否则回退前端 /login。
     *
     * @param provider         登录来源
     * @param code             厂商返回的授权码
     * @param state            厂商回传的 state
     * @param error            厂商返回的错误标识（用户拒绝授权等）
     * @param errorDescription 厂商返回的错误描述
     * @param clientIp         客户端 IP，用于 users.last_login_ip 与 user_tokens.ip
     * @return 前端回跳地址（成功带 oauth_session，失败带 oauth_error）
     */
    String handleCallback(OAuthProvider provider, String code, String state, String error,
                          String errorDescription, String clientIp);

    /**
     * 校验并消费一次性 oauth_session，兑换站内令牌与用户信息。
     *
     * @param provider 登录来源
     * @param session  回调重定向带回的一次性会话 id
     * @return 站内令牌与用户信息
     */
    OAuthSessionResponse exchangeSession(OAuthProvider provider, String session);

    /**
     * 校验并消费一次性 state（供 OAuth 回调接口使用）。
     *
     * @param provider 登录来源
     * @param state    回调携带的 state
     * @return state 记录；不存在、已过期、格式非法或厂商不匹配时返回 null
     */
    OAuthStateRecord consumeState(OAuthProvider provider, String state);
}
