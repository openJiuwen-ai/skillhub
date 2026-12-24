package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.openjiuwen.iam.config.OAuthProperties;
import com.openjiuwen.iam.dto.OAuthSessionResponse;
import com.openjiuwen.iam.entity.UserTokens;
import com.openjiuwen.iam.oauth.OAuthProviderClient;
import com.openjiuwen.iam.oauth.OAuthProviderConfigValidator;
import com.openjiuwen.iam.oauth.OAuthRedirectValidator;
import com.openjiuwen.iam.oauth.OAuthSessionRecord;
import com.openjiuwen.iam.oauth.OAuthSessionStore;
import com.openjiuwen.iam.oauth.OAuthSessionUser;
import com.openjiuwen.iam.oauth.OAuthStateRecord;
import com.openjiuwen.iam.oauth.OAuthStateStore;
import com.openjiuwen.iam.oauth.OAuthUrlUtils;
import com.openjiuwen.iam.oauth.OAuthUserProfile;
import com.openjiuwen.iam.oauth.SecureTokenGenerator;
import com.openjiuwen.iam.service.AuthService;
import com.openjiuwen.iam.service.OAuthLoginService;
import com.openjiuwen.iam.service.UserTokensService;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.OAuthProvider;
import com.openjiuwen.common.enums.UserRole;
import com.openjiuwen.common.enums.UserStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OAuth 授权登录业务编排实现。
 *
 * <p>授权跳转链路与 Python 工程一致：
 * <ol>
 *     <li>校验厂商是否启用、客户端 ID 与回调地址等配置是否完整；</li>
 *     <li>校验 redirect_to（存在时必须为 http 回环地址）；</li>
 *     <li>生成一次性 state 并写入 Redis，记录回调回跳目标；</li>
 *     <li>拼装厂商授权地址（client_id、redirect_uri、response_type=code、scope、state）后 302 跳转。</li>
 * </ol>
 *
 * <p>登录回调链路：
 * <ol>
 *     <li>校验配置与厂商错误，消费一次性 state；</li>
 *     <li>用授权码换第三方 access_token，拉取用户资料；</li>
 *     <li>按 provider + provider_user_id 注册/更新用户，签发站内令牌并写入 user_tokens；</li>
 *     <li>写入一次性 oauth_session，重定向前端兑换站内令牌。</li>
 * </ol>
 */
@Service
@Primary
public class OAuthLoginServiceImpl implements OAuthLoginService {

    private static final Logger log = LoggerFactory.getLogger(OAuthLoginServiceImpl.class);

    /** 授权码模式固定响应类型 */
    private static final String RESPONSE_TYPE_CODE = "code";

    /** redirect_to 非法时的提示 */
    private static final String INVALID_REDIRECT_MESSAGE = "redirect_to 仅允许 http 回环地址（127.0.0.1 / ::1）";

    /** 前端默认访问地址，配置缺失时兜底 */
    private static final String DEFAULT_FRONTEND_ORIGIN = "http://localhost:9002";

    /** 站内令牌类型 */
    private static final String TOKEN_TYPE_BEARER = "bearer";

    /** 查询参数与错误提示的最大长度，避免异常超长值生成超大跳转地址 */
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500;

    /** users.login / users.name 最大长度 */
    private static final int MAX_LOGIN_LENGTH = 128;

    /** users.email 最大长度 */
    private static final int MAX_EMAIL_LENGTH = 255;

    /** users.last_login_ip / user_tokens.ip 最大长度 */
    private static final int MAX_IP_LENGTH = 64;

    /** 初始管理员配置中显式指定按登录名匹配的前缀 */
    private static final String INITIAL_ADMIN_LOGIN_PREFIX = "login:";

    /** 初始管理员配置中显式指定按第三方用户 ID 匹配的前缀 */
    private static final String INITIAL_ADMIN_ID_PREFIX = "id:";

    private final OAuthProperties oauthProperties;

    private final OAuthStateStore oauthStateStore;

    private final OAuthSessionStore oauthSessionStore;

    private final OAuthProviderConfigValidator oauthProviderConfigValidator;

    private final OAuthProviderClient oauthProviderClient;

    private final UsersService usersService;

    private final UserTokensService userTokensService;

    private final AuthService authService;

    /**
     * 构造 OAuth 登录服务。
     *
     * @param oauthProperties            OAuth 配置
     * @param oauthStateStore            state 存储
     * @param oauthSessionStore          一次性会话存储
     * @param oauthProviderConfigValidator 厂商配置校验器
     * @param oauthProviderClient        厂商 HTTP 客户端
     * @param usersService               用户表级服务
     * @param userTokensService          登录令牌表级服务
     * @param authService                站内会话/认证服务
     */
    public OAuthLoginServiceImpl(OAuthProperties oauthProperties,
                                 OAuthStateStore oauthStateStore,
                                 OAuthSessionStore oauthSessionStore,
                                 OAuthProviderConfigValidator oauthProviderConfigValidator,
                                 OAuthProviderClient oauthProviderClient,
                                 UsersService usersService,
                                 UserTokensService userTokensService,
                                 AuthService authService) {
        this.oauthProperties = oauthProperties;
        this.oauthStateStore = oauthStateStore;
        this.oauthSessionStore = oauthSessionStore;
        this.oauthProviderConfigValidator = oauthProviderConfigValidator;
        this.oauthProviderClient = oauthProviderClient;
        this.usersService = usersService;
        this.userTokensService = userTokensService;
        this.authService = authService;
    }

    /**
     * 系统启动完成后检查系统管理员状态并输出引导日志。
     *
     * <p>这里只做启动期检查以便运维确认配置；真正的授予在 OAuth 登录回调时执行，
     * 并重新检查 SYSTEM_ADMIN 是否存在。查询失败只记录告警，不影响应用启动。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void logInitialAdminStatus() {
        if (!StringUtils.hasText(configuredInitialAdminIdentity())) {
            log.info("未配置 INITIAL_ADMIN_PROVIDER_ID，跳过首个系统管理员引导");
            return;
        }
        try {
            if (hasSystemAdmin()) {
                log.info("启动检查：users 表已存在 SYSTEM_ADMIN，忽略 INITIAL_ADMIN_PROVIDER_ID");
            } else {
                log.info("启动检查：users 表尚无 SYSTEM_ADMIN，等待指定的 OAuth 账号登录后自动授予");
            }
        } catch (RuntimeException ex) {
            // 启动引导属于可选能力，数据库短暂异常不能阻止应用启动；登录时仍会重新判断
            log.warn("启动检查 SYSTEM_ADMIN 失败，首个系统管理员引导暂不可用", ex);
        }
    }

    /**
     * 生成并保存 state，拼装厂商授权地址。
     *
     * @param provider   登录来源
     * @param redirectTo 本地客户端回跳地址，可为空
     * @return 厂商授权页完整地址
     */
    @Override
    public String buildAuthorizationUrl(OAuthProvider provider, String redirectTo) {
        OAuthProperties.Provider config = oauthProviderConfigValidator.requireReady(provider);
        String validatedRedirectTo = OAuthRedirectValidator.validate(redirectTo);
        // 与 Python 一致：未传或空串按“未指定回跳目标”处理；传了值但不合法直接 400，不回退默认
        if (redirectTo != null && !redirectTo.isEmpty() && validatedRedirectTo == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, INVALID_REDIRECT_MESSAGE);
        }
        String state = oauthStateStore.create(provider, validatedRedirectTo);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", config.getClientId());
        params.put("redirect_uri", config.getRedirectUri());
        params.put("response_type", RESPONSE_TYPE_CODE);
        // AgentOS 授权请求不携带 scope，GitCode / GitHub 按配置携带
        if (provider != OAuthProvider.AGENTOS) {
            params.put("scope", config.getScope());
        }
        params.put("state", state);

        String authorizationUrl = OAuthUrlUtils.appendQueryParams(config.getAuthorizeUrl(), params);
        log.info("OAuth 授权跳转 provider={}", provider.getCode());
        return authorizationUrl;
    }

    /**
     * 构造授权入口失败时回跳前端登录页的地址。
     *
     * @param provider   登录来源
     * @param redirectTo 本地客户端回跳地址，可为空或非法
     * @param error      入口失败原因
     * @return 前端回跳地址
     */
    @Override
    public String buildStartErrorRedirect(OAuthProvider provider, String redirectTo, BizException error) {
        String validatedRedirectTo = OAuthRedirectValidator.validate(redirectTo);
        log.warn("OAuth 入口不可用 provider={}, code={}, message={}", provider.getCode(), error.getCode(),
                error.getMessage());
        return errorRedirect(validatedRedirectTo, error);
    }

    /**
     * 处理 OAuth 登录回调，并返回浏览器应跳转的前端地址。
     *
     * @param provider         登录来源
     * @param code             厂商返回的授权码
     * @param state            厂商回传的 state
     * @param error            厂商返回的错误标识（用户拒绝授权等）
     * @param errorDescription 厂商返回的错误描述
     * @param clientIp         客户端 IP
     * @return 前端回跳地址
     */
    @Override
    public String handleCallback(OAuthProvider provider, String code, String state, String error,
                                 String errorDescription, String clientIp) {
        String redirectTo = null;
        try {
            // 预先读取 state 记录，供配置错误、用户取消授权等早期错误分支定位回跳目标；
            // 真正继续登录前仍会原子消费 state
            redirectTo = peekRedirectTarget(provider, state);
            oauthProviderConfigValidator.requireReady(provider);

            if (StringUtils.hasText(error)) {
                String message = StringUtils.hasText(errorDescription) ? errorDescription : error;
                throw new BizException(CommonErrorCode.PARAM_INVALID,
                        StringUtils.hasText(message) ? message : "授权已取消");
            }
            if (!StringUtils.hasText(code) || !StringUtils.hasText(state)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "缺少授权参数");
            }

            OAuthStateRecord stateRecord = consumeState(provider, state);
            if (stateRecord == null) {
                // state 无效时不信任其 redirect_to，回退默认前端 /login
                redirectTo = null;
                throw new BizException(CommonErrorCode.UNAUTHORIZED, "状态无效或已过期，请重新登录");
            }
            // state 记录中的 redirect_to 在 /start 已校验，这里再次校验以纵深防御
            redirectTo = OAuthRedirectValidator.validate(stateRecord.getRedirectTo());

            String providerAccessToken = oauthProviderClient.exchangeCode(provider, code);
            OAuthUserProfile profile = oauthProviderClient.fetchUserProfile(provider, providerAccessToken);
            if (profile == null || !StringUtils.hasText(profile.getProviderUserId())) {
                throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE,
                        "获取 " + provider.getLabel() + " 用户信息失败");
            }
            // 第三方 access_token 在这里完成资料拉取后即丢弃，不落库、不写入会话
            IssuedLogin issuedLogin = provisionUserAndIssueToken(provider, profile, clientIp);

            OAuthSessionRecord sessionRecord = OAuthSessionRecord.builder()
                    .provider(provider.getCode())
                    .accessToken(issuedLogin.token())
                    .tokenType(TOKEN_TYPE_BEARER)
                    .user(OAuthSessionUser.builder()
                            .id(issuedLogin.user().getUserId())
                            .name(issuedLogin.user().getName())
                            .login(issuedLogin.user().getLogin())
                            .build())
                    .build();
            String session = oauthSessionStore.create(provider, sessionRecord);

            Map<String, String> params = new LinkedHashMap<>();
            params.put("oauth_session", session);
            params.put("oauth_provider", provider.getCode());
            String target = loginRedirectTarget(redirectTo);
            log.info("OAuth 登录成功 provider={}, userId={}", provider.getCode(), issuedLogin.user().getUserId());
            return OAuthUrlUtils.appendQueryParams(target, params);
        } catch (BizException ex) {
            log.warn("OAuth 回调失败 provider={}, code={}, message={}", provider.getCode(), ex.getCode(),
                    ex.getMessage());
            return errorRedirect(redirectTo, ex);
        } catch (Exception ex) {
            // 不打印请求参数与第三方响应，避免授权码、令牌泄露
            log.error("OAuth 回调处理异常 provider={}, exception={}", provider.getCode(),
                    ex.getClass().getName());
            return errorRedirect(redirectTo,
                    new BizException(CommonErrorCode.INTERNAL_ERROR, "登录处理失败"));
        }
    }

    /**
     * 校验并消费一次性 oauth_session，兑换站内令牌与用户信息。
     *
     * @param provider 登录来源
     * @param session  回调重定向带回的一次性会话 id
     * @return 站内令牌与用户信息
     */
    @Override
    public OAuthSessionResponse exchangeSession(OAuthProvider provider, String session) {
        OAuthSessionRecord record = oauthSessionStore.consume(provider, session);
        if (record == null || !StringUtils.hasText(record.getAccessToken())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "会话已过期或无效");
        }
        log.info("OAuth 会话换取成功 provider={}", provider.getCode());
        return OAuthSessionResponse.builder()
                .provider(record.getProvider())
                .accessToken(record.getAccessToken())
                .tokenType(record.getTokenType())
                .user(record.getUser())
                .build();
    }

    /**
     * 校验并消费一次性 state。
     *
     * @param provider 登录来源
     * @param state    回调携带的 state
     * @return state 记录；无效时返回 null
     */
    @Override
    public OAuthStateRecord consumeState(OAuthProvider provider, String state) {
        return oauthStateStore.consume(provider, state);
    }

    /**
     * 注册或更新用户并签发站内登录令牌。
     *
     * <p>用户以 (provider, provider_user_id) 唯一；同一第三方账号只维护一行，不同 provider 不合并。
     * 停用用户返回 403 并删除该用户全部登录令牌，不签发新令牌。
     *
     * @param provider 登录来源
     * @param profile  第三方用户资料
     * @param clientIp 客户端 IP
     * @return 站内用户与新签发的令牌
     */
    private IssuedLogin provisionUserAndIssueToken(OAuthProvider provider, OAuthUserProfile profile,
                                                    String clientIp) {
        String providerUserId = profile.getProviderUserId().trim();
        if (providerUserId.length() > 255) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE,
                    provider.getLabel() + " 用户标识过长");
        }
        String login = limitText(StringUtils.hasText(profile.getLogin()) ? profile.getLogin().trim()
                : providerUserId, MAX_LOGIN_LENGTH);
        String name = limitText(StringUtils.hasText(profile.getName()) ? profile.getName().trim()
                : login, MAX_LOGIN_LENGTH);
        String email = limitText(trimToNull(profile.getEmail()), MAX_EMAIL_LENGTH);
        String ip = limitText(trimToNull(clientIp), MAX_IP_LENGTH);
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);

        Users user = findUser(provider, providerUserId);
        boolean existing = user != null;
        if (user == null) {
            // 数据库尚无 SYSTEM_ADMIN 时，命中配置的首个 OAuth 账号直接以管理员角色创建
            boolean bootstrapAdmin = shouldGrantInitialAdmin(provider, providerUserId, login);
            user = Users.builder()
                    .provider(provider.getCode())
                    .providerUserId(providerUserId)
                    .login(login)
                    .name(name)
                    .email(email)
                    .roleCode(bootstrapAdmin ? UserRole.SYSTEM_ADMIN.getCode() : UserRole.USER.getCode())
                    .status(UserStatus.ACTIVE.getCode())
                    .lastLoginAt(now)
                    .lastLoginIp(ip)
                    .createTime(now)
                    .updateTime(now)
                    .build();
            try {
                if (!usersService.save(user)) {
                    throw new BizException(CommonErrorCode.INTERNAL_ERROR, "用户注册失败");
                }
                if (bootstrapAdmin) {
                    log.info("首个系统管理员已自动授予 provider={}, userId={}", provider.getCode(), user.getUserId());
                }
            } catch (DuplicateKeyException ex) {
                // 并发首次登录由唯一键兜底：冲突后按 provider + provider_user_id 复用已创建用户
                user = findUser(provider, providerUserId);
                if (user == null) {
                    throw new BizException(CommonErrorCode.CONFLICT, "登录名已被占用");
                }
                existing = true;
            }
        }

        if (UserStatus.DISABLED.getCode().equals(user.getStatus())) {
            // 停用即踢线：失效认证缓存并删除该用户全部登录令牌后再拒绝本次登录
            authService.revokeUserSessions(user.getUserId());
            throw new BizException(CommonErrorCode.FORBIDDEN, "账号已停用");
        }

        if (existing) {
            // 命中引导配置且尚无管理员时，允许把既有普通账号提升为系统管理员；已有管理员后不再提升
            boolean promoted = false;
            if (!UserRole.SYSTEM_ADMIN.getCode().equals(user.getRoleCode())
                    && shouldGrantInitialAdmin(provider, providerUserId, login)) {
                user.setRoleCode(UserRole.SYSTEM_ADMIN.getCode());
                promoted = true;
            }
            // 每次登录刷新资料快照与最近登录信息；角色、状态不随第三方资料变化
            user.setLogin(login);
            user.setName(name);
            if (StringUtils.hasText(email)) {
                user.setEmail(email);
            }
            user.setLastLoginAt(now);
            user.setLastLoginIp(ip);
            user.setUpdateTime(now);
            try {
                if (!usersService.updateById(user)) {
                    throw new BizException(CommonErrorCode.INTERNAL_ERROR, "用户信息更新失败");
                }
            } catch (DuplicateKeyException ex) {
                // 第三方登录名变更后与其他账号冲突，拒绝本次登录
                throw new BizException(CommonErrorCode.CONFLICT, "登录名已被占用");
            }
            if (promoted) {
                // 旧令牌缓存中仍是普通用户角色，清理后下一次请求重新加载管理员权限
                authService.evictUserCache(user.getUserId());
                log.info("既有用户已自动提升为首个系统管理员 provider={}, userId={}", provider.getCode(),
                        user.getUserId());
            }
        }

        String token = SecureTokenGenerator.generate();
        UserTokens tokenRow = UserTokens.builder()
                .userId(user.getUserId())
                .token(token)
                .provider(provider.getCode())
                .ip(ip)
                .lastActiveAt(now)
                .createTime(now)
                .build();
        if (!userTokensService.save(tokenRow)) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "登录令牌签发失败");
        }
        return new IssuedLogin(user, token);
    }

    /**
     * 判断本次登录是否应自动授予 SYSTEM_ADMIN。
     *
     * <p>只有命中配置且当前仍无 SYSTEM_ADMIN 时才返回 true；已有系统管理员后，
     * 配置账号仅按普通账号角色处理，不再自动提升。
     *
     * @param provider       登录来源
     * @param providerUserId 第三方用户唯一标识
     * @param login          第三方登录名
     * @return 应授予系统管理员角色返回 true
     */
    private boolean shouldGrantInitialAdmin(OAuthProvider provider, String providerUserId, String login) {
        return isInitialAdminTarget(provider, providerUserId, login) && !hasSystemAdmin();
    }

    /**
     * 判断 OAuth 账号是否命中首个系统管理员配置。
     *
     * <p>配置支持以下写法：
     * <ul>
     *     <li>{@code provider:identifier}：identifier 同时匹配 provider_user_id 与 login；</li>
     *     <li>{@code provider:id:identifier}：仅匹配 provider_user_id；</li>
     *     <li>{@code provider:login:identifier}：仅匹配 login；</li>
     *     <li>{@code identifier}：仅匹配 provider_user_id，不限定厂商。</li>
     * </ul>
     *
     * @param provider       登录来源
     * @param providerUserId 第三方用户唯一标识
     * @param login          第三方登录名
     * @return 命中配置返回 true
     */
    private boolean isInitialAdminTarget(OAuthProvider provider, String providerUserId, String login) {
        if (provider == null) {
            return false;
        }
        String configured = configuredInitialAdminIdentity();
        if (!StringUtils.hasText(configured)) {
            return false;
        }
        String thirdPartyId = trimToNull(providerUserId);
        String loginName = trimToNull(login);
        int separator = configured.indexOf(':');
        if (separator < 0) {
            // 未限定厂商时只匹配稳定的 provider_user_id，避免同名 login 被其他厂商冒用
            return configured.equals(thirdPartyId);
        }
        String providerCode = configured.substring(0, separator).trim();
        if (!provider.getCode().equalsIgnoreCase(providerCode)) {
            return false;
        }
        String identity = configured.substring(separator + 1).trim();
        if (identity.startsWith(INITIAL_ADMIN_LOGIN_PREFIX)) {
            return equalsInitialAdminIdentity(
                    identity.substring(INITIAL_ADMIN_LOGIN_PREFIX.length()).trim(), loginName);
        }
        if (identity.startsWith(INITIAL_ADMIN_ID_PREFIX)) {
            return equalsInitialAdminIdentity(identity.substring(INITIAL_ADMIN_ID_PREFIX.length()).trim(),
                    thirdPartyId);
        }
        return equalsInitialAdminIdentity(identity, thirdPartyId)
                || equalsInitialAdminIdentity(identity, loginName);
    }

    /**
     * 查询 users 表是否已存在系统管理员。
     *
     * @return 存在 SYSTEM_ADMIN 返回 true
     */
    private boolean hasSystemAdmin() {
        Long adminCount = usersService.count(new LambdaQueryWrapper<Users>()
                .eq(Users::getRoleCode, UserRole.SYSTEM_ADMIN.getCode()));
        return adminCount != null && adminCount > 0;
    }

    /**
     * 读取去除首尾空白后的初始管理员配置。
     *
     * @return 配置值；未配置返回空串
     */
    private String configuredInitialAdminIdentity() {
        String configured = oauthProperties.getInitialAdminProviderId();
        return configured == null ? "" : configured.trim();
    }

    /**
     * 比较两个身份文本，空值不视为匹配。
     *
     * @param expected 配置中的身份
     * @param actual   登录用户资料中的身份
     * @return 完全相同返回 true
     */
    private static boolean equalsInitialAdminIdentity(String expected, String actual) {
        return StringUtils.hasText(expected) && expected.equals(actual);
    }

    /**
     * 按 provider + provider_user_id 查询用户。
     *
     * @param provider       登录来源
     * @param providerUserId 第三方用户唯一标识
     * @return 用户；不存在返回 null
     */
    private Users findUser(OAuthProvider provider, String providerUserId) {
        return usersService.getOne(new LambdaQueryWrapper<Users>()
                .eq(Users::getProvider, provider.getCode())
                .eq(Users::getProviderUserId, providerUserId));
    }

    /**
     * 读取 state 记录中的回跳目标并再次校验回环白名单。
     *
     * @param provider 登录来源
     * @param state    state
     * @return 校验通过的回跳地址；否则返回 null
     */
    private String peekRedirectTarget(OAuthProvider provider, String state) {
        OAuthStateRecord record = oauthStateStore.peek(provider, state);
        return record == null ? null : OAuthRedirectValidator.validate(record.getRedirectTo());
    }

    /**
     * 计算前端回跳目标：合法的本地回环 redirect_to 优先，否则回退前端 /login。
     *
     * @param redirectTo redirect_to
     * @return 回跳目标
     */
    private String loginRedirectTarget(String redirectTo) {
        String validated = OAuthRedirectValidator.validate(redirectTo);
        if (validated != null) {
            return validated;
        }
        String origin = oauthProperties.getFrontendOrigin();
        if (!StringUtils.hasText(origin)) {
            origin = DEFAULT_FRONTEND_ORIGIN;
        }
        origin = origin.trim();
        while (origin.endsWith("/")) {
            origin = origin.substring(0, origin.length() - 1);
        }
        return origin + "/login";
    }

    /**
     * 构造失败回跳地址，把错误信息、HTTP 状态与业务错误码带到前端。
     *
     * @param redirectTo 已校验的回跳目标
     * @param ex         业务异常
     * @return 失败回跳地址
     */
    private String errorRedirect(String redirectTo, BizException ex) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("oauth_error", limitText(ex.getMessage(), MAX_ERROR_MESSAGE_LENGTH));
        params.put("oauth_status", String.valueOf(ex.getHttpStatus().value()));
        params.put("oauth_error_code", String.valueOf(ex.getCode()));
        return OAuthUrlUtils.appendQueryParams(loginRedirectTarget(redirectTo), params);
    }

    /**
     * 去除首尾空白，空串返回 null。
     *
     * @param value 原始值
     * @return 去空白后的文本或 null
     */
    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * 按数据库列长度截断文本，null 保持 null。
     *
     * @param value     原始文本
     * @param maxLength 最大长度
     * @return 截断后的文本
     */
    private static String limitText(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /**
     * 本次成功登录结果：站内用户与站内登录令牌。
     *
     * @param user  站内用户
     * @param token 站内登录令牌
     */
    private record IssuedLogin(Users user, String token) {
    }
}
