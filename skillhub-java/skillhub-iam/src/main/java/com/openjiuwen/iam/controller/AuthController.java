package com.openjiuwen.iam.controller;

import com.openjiuwen.iam.context.AuthContextHolder;
import com.openjiuwen.iam.dto.CurrentUserResponse;
import com.openjiuwen.iam.dto.OAuthProviderStatus;
import com.openjiuwen.iam.dto.OAuthSessionRequest;
import com.openjiuwen.iam.dto.OAuthSessionResponse;
import com.openjiuwen.iam.oauth.OAuthProviderConfigValidator;
import com.openjiuwen.iam.service.AuthService;
import com.openjiuwen.iam.service.OAuthLoginService;
import com.openjiuwen.common.enums.OAuthProvider;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.RequireLogin;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;

/**
 * 身份认证与 OAuth 登录接口。
 *
 * <p>实际访问路径由公共 {@code WebMvcConfig} 统一加 {@code /api/v1} 前缀：
 * <ul>
 *     <li>{@code GET /api/v1/auth/me}：当前用户查询；</li>
 *     <li>{@code GET /api/v1/auth/oauth/providers}：登录方式启用与配置状态；</li>
 *     <li>{@code GET /api/v1/auth/oauth/{provider}/start}（兼容 {@code /authorize}）：OAuth 授权跳转；</li>
 *     <li>{@code GET /api/v1/auth/oauth/{provider}/callback}：OAuth 登录回调；</li>
 *     <li>{@code POST /api/v1/auth/oauth/{provider}/session}：一次性会话换取站内令牌。</li>
 * </ul>
 */
@RestController
@RequestMapping("/auth")
public class AuthController {

    private final AuthService authService;

    private final OAuthLoginService oauthLoginService;

    private final OAuthProviderConfigValidator oauthProviderConfigValidator;

    /**
     * 构造认证控制器。
     *
     * @param authService                  认证服务
     * @param oauthLoginService            OAuth 登录服务
     * @param oauthProviderConfigValidator OAuth 厂商配置校验器
     */
    public AuthController(AuthService authService, OAuthLoginService oauthLoginService,
                          OAuthProviderConfigValidator oauthProviderConfigValidator) {
        this.authService = authService;
        this.oauthLoginService = oauthLoginService;
        this.oauthProviderConfigValidator = oauthProviderConfigValidator;
    }

    /**
     * 当前用户查询：校验登录令牌并返回用户、角色与权限码。
     *
     * <p>由登录认证过滤器完成登录校验并写入 AuthContext，这里直接复用，避免重复查询令牌。
     *
     * @param request HTTP 请求
     * @return 当前用户、角色与权限码
     */
    @RequireLogin
    @GetMapping("/me")
    public Result<CurrentUserResponse> me(HttpServletRequest request) {
        return Result.success(authService.currentUser(AuthContextHolder.require(request)));
    }

    /**
     * OAuth 授权跳转：重定向到对应厂商授权页。
     *
     * <p>浏览器直接访问；成功返回 302 与厂商授权地址。厂商未启用、配置不完整或
     * redirect_to 非法时同样返回 302，但回跳前端登录页并携带 {@code oauth_error} 等参数，
     * 由登录页统一展示错误，避免浏览器停留在原始 JSON 响应。
     *
     * <p>同时兼容详细设计文档与前端约定的 {@code /authorize} 路径，两个路径行为完全一致。
     *
     * @param provider   登录来源：gitcode / github / agentos
     * @param redirectTo 本地客户端（loopback）回调地址，登录完成后 oauth_session 将 302 到该地址而非前端 /login
     * @return 302 跳转响应
     */
    @GetMapping({"/oauth/{provider}/start", "/oauth/{provider}/authorize"})
    public ResponseEntity<Void> start(
            @PathVariable("provider") OAuthProvider provider,
            @RequestParam(value = "redirect_to", required = false) String redirectTo) {
        try {
            String authorizationUrl = oauthLoginService.buildAuthorizationUrl(provider, redirectTo);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, authorizationUrl)
                    .build();
        } catch (BizException ex) {
            String redirectUrl = oauthLoginService.buildStartErrorRedirect(provider, redirectTo, ex);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, redirectUrl)
                    .build();
        }
    }

    /**
     * 查询登录方式状态：是否启用、配置是否完整、是否可发起授权。
     *
     * <p>登录页入口仍由站点开关控制，管理页可据 {@code configured=false} 提示已启用但未配置的
     * 登录方式；入口 {@code /start} 会再次校验配置，未就绪时回跳登录页并携带错误参数。
     *
     * @return 各 OAuth 厂商状态
     */
    @GetMapping("/oauth/providers")
    public Result<List<OAuthProviderStatus>> providers() {
        List<OAuthProviderStatus> statuses = Arrays.stream(OAuthProvider.values())
                .map(provider -> {
                    boolean enabled = oauthProviderConfigValidator.isEnabled(provider);
                    boolean configured = oauthProviderConfigValidator.isConfigured(provider);
                    return OAuthProviderStatus.builder()
                            .provider(provider.getCode())
                            .name(provider.getLabel())
                            .enabled(enabled)
                            .configured(configured)
                            .ready(enabled && configured)
                            .build();
                })
                .toList();
        return Result.success(statuses);
    }

    /**
     * OAuth 登录回调：厂商授权完成后浏览器回跳入口。
     *
     * <p>校验 state、换第三方令牌、拉取用户资料、注册/更新用户并签发站内令牌后，
     * 302 跳转回前端（或 /start 指定的本地回环地址）：成功携带一次性 oauth_session，
     * 失败携带 oauth_error 等错误参数。
     *
     * @param provider         登录来源：gitcode / github / agentos
     * @param code             厂商返回的授权码
     * @param state            厂商回传的 state
     * @param error            厂商返回的错误标识（用户拒绝授权等）
     * @param errorDescription 厂商返回的错误描述
     * @param request          HTTP 请求，用于获取客户端 IP
     * @return 前端回跳的 302 响应
     */
    @GetMapping("/oauth/{provider}/callback")
    public ResponseEntity<Void> callback(
            @PathVariable("provider") OAuthProvider provider,
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "error", required = false) String error,
            @RequestParam(value = "error_description", required = false) String errorDescription,
            HttpServletRequest request) {
        String redirectUrl = oauthLoginService.handleCallback(provider, code, state, error, errorDescription,
                request.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, redirectUrl)
                .build();
    }

    /**
     * OAuth 会话换取：前端用回调带回的一次性 oauth_session 兑换站内令牌与用户信息。
     *
     * <p>使用 POST + JSON body，避免 session 出现在 GET query、反向代理日志与 Referer 中；
     * 会话一次性消费，过期/重复兑换返回参数错误。
     *
     * @param provider 登录来源
     * @param body     会话换取请求
     * @return 站内令牌与用户信息
     */
    @PostMapping("/oauth/{provider}/session")
    public Result<OAuthSessionResponse> exchangeSession(
            @PathVariable("provider") OAuthProvider provider,
            @Valid @RequestBody OAuthSessionRequest body) {
        return Result.success(oauthLoginService.exchangeSession(provider, body.getSession()));
    }
}
