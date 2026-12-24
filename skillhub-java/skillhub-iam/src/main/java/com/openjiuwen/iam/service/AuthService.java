package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.openjiuwen.iam.cache.AuthCacheEntry;
import com.openjiuwen.iam.cache.AuthTokenCacheService;
import com.openjiuwen.iam.context.AuthContext;
import com.openjiuwen.iam.dto.CurrentUserResponse;
import com.openjiuwen.iam.entity.UserTokens;
import com.openjiuwen.common.constant.HeaderConstants;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.UserRole;
import com.openjiuwen.common.enums.UserStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.AccessPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 站内会话与登录令牌认证服务。
 *
 * <p>校验 {@code Authorization: Bearer <token>}：按 user_tokens.token（uk_token）点查令牌，
 * 加载用户并校验 status=active，返回用户、角色与权限码；同时按“同一令牌 5 分钟内最多刷新一次”
 * 的规则异步刷新 last_active_at。
 *
 * <p>认证结果按令牌 SHA-256 摘要缓存在 Redis（7 天空闲），缓存用户、角色与权限码；
 * 登出、停用、角色变更时需调用 {@link #evictUserCache} / {@link #evictSession} 主动失效。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    /** 同一令牌刷新 last_active_at 的最小间隔（分钟） */
    private static final int LAST_ACTIVE_REFRESH_MINUTES = 5;

    /** user_tokens.token 列长度上限 */
    private static final int TOKEN_MAX_LENGTH = 128;

    private final UserTokensService userTokensService;

    private final UsersService usersService;

    private final LoginTokenActivityService loginTokenActivityService;

    private final AuthTokenCacheService authTokenCacheService;

    /**
     * 构造认证服务。
     *
     * @param userTokensService          登录令牌表级服务
     * @param usersService               站内用户表级服务
     * @param loginTokenActivityService  令牌最近活跃时间异步刷新服务
     * @param authTokenCacheService      登录令牌认证缓存
     */
    public AuthService(UserTokensService userTokensService, UsersService usersService,
                       LoginTokenActivityService loginTokenActivityService,
                       AuthTokenCacheService authTokenCacheService) {
        this.userTokensService = userTokensService;
        this.usersService = usersService;
        this.loginTokenActivityService = loginTokenActivityService;
        this.authTokenCacheService = authTokenCacheService;
    }

    /**
     * 校验登录令牌并构建当前请求的身份与权限上下文。
     *
     * @param authorizationHeader Authorization 请求头
     * @return 登录身份与权限上下文
     */
    public AuthContext authenticate(String authorizationHeader) {
        String tokenValue = extractBearerToken(authorizationHeader);
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        LocalDateTime cutoff = now.minusMinutes(LAST_ACTIVE_REFRESH_MINUTES);

        // 优先命中认证缓存，避免重复查询令牌与用户
        AuthCacheEntry cached = authTokenCacheService.get(tokenValue);
        if (cached != null) {
            if (!UserStatus.ACTIVE.getCode().equals(cached.getStatus())) {
                authTokenCacheService.evict(tokenValue);
                throw new BizException(CommonErrorCode.UNAUTHORIZED);
            }
            if (StringUtils.hasText(cached.getUserId()) && StringUtils.hasText(cached.getTokenId())
                    && authTokenCacheService.touch(tokenValue)) {
                refreshActivityIfNeeded(tokenValue, cached, now, cutoff);
                return toContext(cached);
            }
            // 缓存条目损坏或 key 已失效，删除后回退数据库校验
            authTokenCacheService.evict(tokenValue);
        }

        UserTokens token = userTokensService.getOne(new LambdaQueryWrapper<UserTokens>()
                .eq(UserTokens::getToken, tokenValue));
        if (token == null || !StringUtils.hasText(token.getUserId())) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        Users user = usersService.getById(token.getUserId());
        if (user == null || !UserStatus.ACTIVE.getCode().equals(user.getStatus())) {
            // 用户不存在或已停用均按令牌无效处理，fail-closed
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }

        UserRole role = resolveRole(user.getRoleCode(), user.getUserId());
        Set<String> permissions = role == null ? Collections.emptySet() : RolePermissions.codesOf(role);

        // 同一令牌 5 分钟内最多刷新一次；异步任务内还有条件更新兜底
        if (token.getLastActiveAt() == null || !token.getLastActiveAt().isAfter(cutoff)) {
            token.setLastActiveAt(now);
            loginTokenActivityService.refreshLastActive(token.getTokenId(), now, cutoff);
        }

        AuthContext context = AuthContext.builder()
                .user(user)
                .token(token)
                .role(role)
                .permissions(permissions)
                .build();
        authTokenCacheService.put(tokenValue, toCacheEntry(context));
        return context;
    }

    /**
     * 当前用户查询：校验登录令牌并返回用户、角色与权限码。
     *
     * @param authorizationHeader Authorization 请求头
     * @return 当前用户响应
     */
    public CurrentUserResponse currentUser(String authorizationHeader) {
        return currentUser(authenticate(authorizationHeader));
    }

    /**
     * 当前用户查询：使用已认证的身份上下文返回用户、角色与权限码。
     *
     * @param context 登录身份与权限上下文
     * @return 当前用户响应
     */
    public CurrentUserResponse currentUser(AuthContext context) {
        if (context == null || context.getUser() == null) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        Users user = context.getUser();
        return CurrentUserResponse.builder()
                .user(CurrentUserResponse.UserInfo.builder()
                        .userId(user.getUserId())
                        .provider(user.getProvider())
                        .providerUserId(user.getProviderUserId())
                        .login(user.getLogin())
                        .name(user.getName())
                        .email(user.getEmail())
                        .status(user.getStatus())
                        .build())
                .role(context.getRoleCode())
                .permissions(context.getPermissions())
                .build();
    }

    /**
     * 把登录上下文转换为跨模块使用的访问主体。
     *
     * @param context 登录身份与权限上下文
     * @return 访问主体
     */
    public AccessPrincipal toAccessPrincipal(AuthContext context) {
        if (context == null) {
            return AccessPrincipal.anonymous();
        }
        if (StringUtils.hasText(context.getGroupKeyGroupId())) {
            return AccessPrincipal.groupKey(context.getGroupKeyGroupId());
        }
        if (context.getUser() == null) {
            return AccessPrincipal.anonymous();
        }
        Users user = context.getUser();
        return AccessPrincipal.builder()
                .userId(user.getUserId())
                .provider(user.getProvider())
                .providerUserId(user.getProviderUserId())
                .login(user.getLogin())
                .name(user.getName())
                .email(user.getEmail())
                .role(context.getRole())
                .permissions(context.getPermissions())
                .build();
    }

    /**
     * 失效某个用户的全部登录令牌认证缓存。
     *
     * <p>用户登出、停用、角色变更等场景必须调用；本方法只清理缓存，不删除 user_tokens 行。
     *
     * @param userId 用户 ID
     */
    public void evictUserCache(String userId) {
        if (!StringUtils.hasText(userId)) {
            return;
        }
        List<UserTokens> tokens = userTokensService.list(new LambdaQueryWrapper<UserTokens>()
                .eq(UserTokens::getUserId, userId));
        if (tokens == null || tokens.isEmpty()) {
            return;
        }
        List<String> tokenValues = tokens.stream()
                .map(UserTokens::getToken)
                .filter(StringUtils::hasText)
                .toList();
        authTokenCacheService.evictTokens(tokenValues);
        // 事务提交后再失效一次，避免清理缓存与提交之间被并发请求用旧角色/旧状态重新填充缓存
        evictTokensAfterCommit(tokenValues);
    }

    /**
     * 失效单个令牌的认证缓存。
     *
     * @param tokenValue 站内令牌原文
     */
    public void evictSession(String tokenValue) {
        authTokenCacheService.evict(tokenValue);
    }

    /**
     * 撤销某个用户的全部站内会话：失效缓存并删除 user_tokens 行。
     *
     * <p>用于登出、停用、踢人；与设计“直接删令牌行，立刻失效”一致。角色变更只需调用
     * {@link #evictUserCache}，保留令牌但让下次请求重新加载新角色。
     *
     * @param userId 用户 ID
     */
    public void revokeUserSessions(String userId) {
        if (!StringUtils.hasText(userId)) {
            return;
        }
        List<UserTokens> tokens = userTokensService.list(new LambdaQueryWrapper<UserTokens>()
                .eq(UserTokens::getUserId, userId));
        if (tokens == null || tokens.isEmpty()) {
            return;
        }
        List<String> tokenValues = tokens.stream()
                .map(UserTokens::getToken)
                .filter(StringUtils::hasText)
                .toList();
        authTokenCacheService.evictTokens(tokenValues);
        userTokensService.remove(new LambdaQueryWrapper<UserTokens>()
                .eq(UserTokens::getUserId, userId));
        // 令牌行删除后事务才提交；提交后再失效一次，确保并发请求无法把旧令牌重新写入缓存
        evictTokensAfterCommit(tokenValues);
    }

    /**
     * 当前存在事务时，在事务提交后再次失效指定令牌的认证缓存。
     *
     * <p>缓存失效放在事务提交后兜底，避免“已清理缓存但事务尚未提交”的窗口内被并发请求用旧数据回填；
     * 无事务（例如单元测试直接调用）时只保留调用方已执行的立即失效。
     *
     * @param tokenValues 令牌原文集合
     */
    private void evictTokensAfterCommit(List<String> tokenValues) {
        if (tokenValues == null || tokenValues.isEmpty()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        List<String> snapshot = List.copyOf(tokenValues);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    authTokenCacheService.evictTokens(snapshot);
                } catch (RuntimeException ex) {
                    // 事务已经提交，缓存失效失败只记录日志，不能影响已成功的业务结果
                    log.warn("事务提交后失效登录令牌缓存失败 tokenCount={}, exception={}", snapshot.size(),
                            ex.getClass().getName());
                }
            }
        });
    }

    /**
     * 按 5 分钟节流规则刷新缓存中的最近活跃时间并异步更新数据库。
     *
     * @param tokenValue 令牌原文
     * @param entry      缓存条目
     * @param now        本次请求时间
     * @param cutoff     刷新阈值
     */
    private void refreshActivityIfNeeded(String tokenValue, AuthCacheEntry entry, LocalDateTime now,
                                         LocalDateTime cutoff) {
        if (!StringUtils.hasText(entry.getTokenId())) {
            return;
        }
        if (entry.getLastActiveAt() == null || !entry.getLastActiveAt().isAfter(cutoff)) {
            entry.setLastActiveAt(now);
            authTokenCacheService.put(tokenValue, entry);
            loginTokenActivityService.refreshLastActive(entry.getTokenId(), now, cutoff);
        }
    }

    /**
     * 由缓存条目重建认证上下文。
     *
     * @param entry 缓存条目
     * @return 认证上下文
     */
    private AuthContext toContext(AuthCacheEntry entry) {
        Users user = Users.builder()
                .userId(entry.getUserId())
                .provider(entry.getProvider())
                .providerUserId(entry.getProviderUserId())
                .login(entry.getLogin())
                .name(entry.getName())
                .email(entry.getEmail())
                .roleCode(entry.getRoleCode())
                .status(entry.getStatus())
                .build();
        // 缓存中不保存令牌明文，只保留令牌 ID 与活跃时间
        UserTokens token = UserTokens.builder()
                .tokenId(entry.getTokenId())
                .userId(entry.getUserId())
                .provider(entry.getProvider())
                .lastActiveAt(entry.getLastActiveAt())
                .build();
        UserRole role = resolveRole(entry.getRoleCode(), entry.getUserId());
        Set<String> permissions = entry.getPermissions();
        if (role == null) {
            permissions = Collections.emptySet();
        } else if (permissions == null) {
            permissions = RolePermissions.codesOf(role);
        }
        return AuthContext.builder()
                .user(user)
                .token(token)
                .role(role)
                .permissions(permissions)
                .build();
    }

    /**
     * 由认证上下文生成缓存条目。
     *
     * @param context 认证上下文
     * @return 缓存条目
     */
    private AuthCacheEntry toCacheEntry(AuthContext context) {
        Users user = context.getUser();
        UserTokens token = context.getToken();
        return AuthCacheEntry.builder()
                .tokenId(token == null ? null : token.getTokenId())
                .userId(user.getUserId())
                .provider(user.getProvider())
                .providerUserId(user.getProviderUserId())
                .login(user.getLogin())
                .name(user.getName())
                .email(user.getEmail())
                .roleCode(user.getRoleCode())
                .status(user.getStatus())
                .lastActiveAt(token == null ? null : token.getLastActiveAt())
                .permissions(context.getPermissions())
                .build();
    }

    /**
     * 解析角色编码，非法编码时记录告警并按无角色（无权限）处理。
     *
     * @param roleCode 角色编码
     * @param userId   用户 ID
     * @return 角色枚举；非法返回 null
     */
    private UserRole resolveRole(String roleCode, String userId) {
        if (!StringUtils.hasText(roleCode)) {
            return null;
        }
        try {
            return UserRole.fromCode(roleCode);
        } catch (IllegalArgumentException ex) {
            // 角色编码非法时不下发任何权限或按无角色处理，避免越权
            log.warn("用户角色编码非法 userId={}, roleCode={}", userId, roleCode);
            return null;
        }
    }

    /**
     * 从 Authorization 头提取 Bearer 令牌。
     *
     * @param authorizationHeader Authorization 请求头
     * @return 令牌值
     */
    private String extractBearerToken(String authorizationHeader) {
        if (!StringUtils.hasText(authorizationHeader)) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        String header = authorizationHeader.trim();
        if (!header.regionMatches(true, 0, HeaderConstants.BEARER_PREFIX, 0,
                HeaderConstants.BEARER_PREFIX.length())) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        String token = header.substring(HeaderConstants.BEARER_PREFIX.length()).trim();
        if (!StringUtils.hasText(token) || token.length() > TOKEN_MAX_LENGTH) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return token;
    }
}
