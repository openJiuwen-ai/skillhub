package com.openjiuwen.iam.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.iam.context.AuthContext;
import com.openjiuwen.iam.context.AuthContextHolder;
import com.openjiuwen.iam.service.AuthService;
import com.openjiuwen.iam.service.GroupKeyService;
import com.openjiuwen.common.constant.HeaderConstants;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

/**
 * 登录认证过滤器。
 *
 * <p>职责边界：
 * <ul>
 *     <li>Filter 只负责“认证”：统一解析 {@code Authorization: Bearer}，校验令牌并写入
 *         AuthContext / AccessPrincipal；</li>
 *     <li>权限码校验仍由 {@link com.openjiuwen.iam.interceptor.AuthInterceptor} 根据
 *         {@code @RequirePermission} 注解完成，Filter 不感知 HandlerMethod；</li>
 *     <li>对所有 {@code /api/**} 业务请求默认要求登录，仅显式白名单内的公开接口允许匿名访问；</li>
 *     <li>公开接口携带有效令牌时仍解析登录主体，供公开市场等场景做可选登录；无效令牌按匿名继续。</li>
 * </ul>
 *
 * <p>白名单必须只包含真正公开的接口：当前为 OAuth 登录的 start / callback / session 与
 * 公开站点配置和正常资产列表。资产列表仅对 {@code GET /api/v1/assets} 精确放行；
 * 同路径的本人草稿查询由Controller再次严格校验原始令牌，不采用匿名回退身份。
 * 不放行资产详情、上传发布、草稿保存或其他HTTP方法。其他公开接口需要显式登记到
 * {@link #PUBLIC_PATTERNS}，否则会被默认拒绝。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AuthFilter.class);

    /** 公开接口白名单（Ant 路径模式）。 */
    private static final List<String> PUBLIC_PATTERNS = List.of(
            "/api/v1/auth/oauth/providers",
            "/api/v1/auth/oauth/*/start",
            "/api/v1/auth/oauth/*/authorize",
            "/api/v1/auth/oauth/*/callback",
            "/api/v1/auth/oauth/*/session",
            "/api/v1/site/config"
    );

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    private final AuthService authService;

    private final GroupKeyService groupKeyService;

    private final ObjectMapper objectMapper;

    /**
     * 构造登录认证过滤器。
     *
     * @param authService     认证服务
     * @param groupKeyService 群组访问密钥鉴权服务
     * @param objectMapper    全局 ObjectMapper，用于输出统一错误响应
     */
    @Autowired
    public AuthFilter(AuthService authService, GroupKeyService groupKeyService, ObjectMapper objectMapper) {
        this.authService = authService;
        this.groupKeyService = groupKeyService;
        this.objectMapper = objectMapper;
    }

    /**
     * 兼容旧调用方的构造器，不启用群组访问密钥鉴权；Spring 注入使用上面的完整构造器。
     *
     * @param authService  认证服务
     * @param objectMapper 全局 ObjectMapper，用于输出统一错误响应
     */
    public AuthFilter(AuthService authService, ObjectMapper objectMapper) {
        this(authService, null, objectMapper);
    }

    /**
     * 仅处理业务 API；CORS 预检请求与非 API 请求不参与登录校验。
     *
     * @param request HTTP 请求
     * @return 是否跳过过滤器
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        return !resolvePath(request).startsWith("/api/");
    }

    /**
     * 统一认证：白名单内允许匿名/可选登录，白名单外缺少或携带无效令牌返回 401。
     *
     * @param request     请求
     * @param response    响应
     * @param filterChain 过滤器链
     * @throws ServletException Servlet 异常
     * @throws IOException      IO 异常
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = resolvePath(request);
        // 精确放行列表GET入口，草稿分支由Controller校验身份；不开放/assets/**下的其他受保护接口。
        boolean publicPath = ("GET".equalsIgnoreCase(request.getMethod()) && "/api/v1/assets".equals(path))
                || isPublicPath(path);
        String authorization = request.getHeader(HeaderConstants.AUTHORIZATION);
        String groupKeyHeader = firstNonBlank(request.getHeader(HeaderConstants.GROUP_KEY),
                request.getHeader(HeaderConstants.SYSTEM_TOKEN));
        boolean explicitGroupKey = StringUtils.hasText(groupKeyHeader);
        String groupKey = explicitGroupKey ? stripBearerPrefix(groupKeyHeader) : null;
        if (!explicitGroupKey && StringUtils.hasText(authorization)) {
            String candidate = stripBearerPrefix(authorization);
            if (GroupKeyService.isGroupKeyCredential(candidate)) {
                groupKey = candidate;
            }
        }

        // 群组访问密钥：只建立群组访问上下文，不建立用户登录会话
        if (explicitGroupKey || groupKey != null) {
            if (groupKeyService == null) {
                writeError(response, CommonErrorCode.GROUP_KEY_INVALID);
                return;
            }
            try {
                AccessPrincipal principal = groupKeyService.authenticate(groupKey);
                AuthContext context = AuthContext.builder()
                        .groupKeyGroupId(principal.getGroupKeyGroupId())
                        .permissions(Collections.emptySet())
                        .build();
                AuthContextHolder.set(request, context);
                AccessPrincipalHolder.set(request, principal);
            } catch (BizException ex) {
                // 群组密钥格式非法、已删除或所属群组已删除时直接返回 401
                writeError(response, ex.getCode(), ex.getMessage(), ex.getHttpStatus());
                return;
            } catch (Exception ex) {
                log.error("群组密钥认证失败 uri={}", path, ex);
                writeError(response, CommonErrorCode.INTERNAL_ERROR);
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        if (!StringUtils.hasText(authorization)) {
            if (publicPath) {
                filterChain.doFilter(request, response);
            } else {
                writeError(response, CommonErrorCode.UNAUTHORIZED);
            }
            return;
        }

        try {
            AuthContext context = authService.authenticate(authorization);
            AccessPrincipal principal = authService.toAccessPrincipal(context);
            AuthContextHolder.set(request, context);
            AccessPrincipalHolder.set(request, principal);
        } catch (BizException ex) {
            if (publicPath) {
                // 公开接口携带无效令牌时按匿名访问，避免影响公开市场、OAuth 回跳等场景
                log.debug("公开接口忽略无效登录令牌 uri={}", path);
                filterChain.doFilter(request, response);
                return;
            }
            writeError(response, ex.getCode(), ex.getMessage(), ex.getHttpStatus());
            return;
        } catch (Exception ex) {
            if (publicPath) {
                // 公开接口解析登录态失败时不阻断匿名访问
                log.warn("公开接口解析登录令牌异常，按匿名继续 uri={}, exception={}",
                        path, ex.getClass().getName());
                filterChain.doFilter(request, response);
                return;
            }
            log.error("认证过滤器处理请求失败 uri={}", path, ex);
            writeError(response, CommonErrorCode.INTERNAL_ERROR);
            return;
        }

        filterChain.doFilter(request, response);
    }

    /**
     * 返回第一个非空白字符串。
     *
     * @param values 候选值
     * @return 去除首尾空白后的第一个非空值；全部为空返回 null
     */
    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    /**
     * 去除可能携带的 Bearer 前缀，便于从自定义请求头中解析群组密钥。
     *
     * @param value 请求头值
     * @return 去除 Bearer 前缀并去除首尾空白后的值；空白返回 null
     */
    private String stripBearerPrefix(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String header = value.trim();
        if (header.regionMatches(true, 0, HeaderConstants.BEARER_PREFIX, 0,
                HeaderConstants.BEARER_PREFIX.length())) {
            return header.substring(HeaderConstants.BEARER_PREFIX.length()).trim();
        }
        return header;
    }

    /**
     * 计算当前业务路径，兼容部署在非根 context path 的情况。
     *
     * @param request HTTP 请求
     * @return context path 之后的路径
     */
    private String resolvePath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (StringUtils.hasText(contextPath) && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    /**
     * 判断是否为公开白名单路径。
     *
     * @param path 请求路径
     * @return 命中白名单返回 true
     */
    private boolean isPublicPath(String path) {
        for (String pattern : PUBLIC_PATTERNS) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 输出统一错误响应，用于 Filter 在进入 DispatcherServlet 之前拦截的 401/500。
     *
     * @param response  HTTP 响应
     * @param errorCode 错误码
     * @throws IOException IO 异常
     */
    private void writeError(HttpServletResponse response, CommonErrorCode errorCode) throws IOException {
        writeError(response, errorCode.getCode(), errorCode.getMessage(), errorCode.getHttpStatus());
    }

    /**
     * 输出指定状态码与错误码的统一响应。
     *
     * @param response  HTTP 响应
     * @param code      业务错误码
     * @param message   提示信息
     * @param httpStatus HTTP 状态
     * @throws IOException IO 异常
     */
    private void writeError(HttpServletResponse response, int code, String message, HttpStatus httpStatus)
            throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(httpStatus.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), Result.fail(code, message));
    }
}
