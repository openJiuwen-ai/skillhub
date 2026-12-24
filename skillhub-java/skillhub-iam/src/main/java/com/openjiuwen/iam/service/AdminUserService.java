package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.iam.context.AuthContext;
import com.openjiuwen.iam.dto.AdminUserResponse;
import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.UserRole;
import com.openjiuwen.common.enums.UserStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.common.result.PageResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 管理端用户服务。
 *
 * <p>支持用户分页查询、单角色变更与停用/启用。角色变更清理认证缓存；停用即失效缓存并删除
 * 全部登录令牌；审计日志统一通过 {@link AuditLogWriter} 写入，不直接访问审计表。
 */
@Service
public class AdminUserService {

    private static final Logger log = LoggerFactory.getLogger(AdminUserService.class);

    /** 审计对象类型：用户 */
    private static final String AUDIT_OBJECT_USER = "user";

    /** 审计来源：Web 管理页面 */
    private static final String AUDIT_SOURCE_WEB = "web";

    /** 审计操作：角色变更 */
    private static final String AUDIT_OPERATION_ROLE_UPDATE = "user.role.update";

    /** 审计操作：状态变更 */
    private static final String AUDIT_OPERATION_STATUS_UPDATE = "user.status.update";

    /** 审计状态：成功 */
    private static final String AUDIT_STATUS_SUCCESS = "success";

    /** 审计状态：失败 */
    private static final String AUDIT_STATUS_FAILED = "failed";

    private final UsersService usersService;

    private final AuthService authService;

    private final AuditLogWriter auditLogWriter;

    /**
     * 构造管理端用户服务。
     *
     * @param usersService   共享用户表级服务
     * @param authService    认证/会话服务
     * @param auditLogWriter 审计日志写入服务
     */
    public AdminUserService(UsersService usersService, AuthService authService,
                            AuditLogWriter auditLogWriter) {
        this.usersService = usersService;
        this.authService = authService;
        this.auditLogWriter = auditLogWriter;
    }

    /**
     * 分页查询用户。
     *
     * @param keyword 关键词，匹配登录名 / 显示名 / 邮箱；可为空
     * @param role    角色筛选；可为空
     * @param status  状态筛选；可为空
     * @param pageNum 页码，从 1 开始；为空按默认值
     * @param pageSize 每页条数；为空按默认值，超过上限按上限
     * @return 用户分页结果
     */
    public PageResult<AdminUserResponse> pageUsers(String keyword, UserRole role, UserStatus status,
                                                   Long pageNum, Long pageSize) {
        long normalizedPageNum = PaginationConstants.normalizePageNum(pageNum);
        long normalizedPageSize = PaginationConstants.normalizePageSize(pageSize);

        QueryWrapper<Users> wrapper = new QueryWrapper<>();
        if (StringUtils.hasText(keyword)) {
            String value = keyword.trim();
            wrapper.and(w -> w.like("login", value)
                    .or().like("name", value)
                    .or().like("email", value));
        }
        if (role != null) {
            wrapper.eq("role_code", role.getCode());
        }
        if (status != null) {
            wrapper.eq("status", status.getCode());
        }
        wrapper.orderByDesc("create_time").orderByDesc("user_id");

        Page<Users> page = new Page<>(normalizedPageNum, normalizedPageSize);
        Page<Users> result = usersService.page(page, wrapper);
        if (result == null) {
            return PageResult.empty(normalizedPageNum, normalizedPageSize);
        }
        List<Users> users = result.getRecords();
        List<AdminUserResponse> records = users == null || users.isEmpty()
                ? Collections.emptyList()
                : users.stream().map(this::toResponse).toList();
        return PageResult.of(records, result.getTotal(), normalizedPageNum, normalizedPageSize);
    }

    /**
     * 更新用户单一角色。
     *
     * <p>同一事务内更新用户、清理认证缓存并发布审计事件；不能移除最后一个超级管理员，
     * 也不能降低自己的超级管理员角色。
     *
     * @param userId   目标用户 ID
     * @param newRole  目标角色
     * @param operator 当前管理员
     * @return 更新后的用户信息
     */
    @Transactional
    public AdminUserResponse updateRole(String userId, UserRole newRole, AuthContext operator) {
        long startNanos = System.nanoTime();
        Users operatorUser = requireOperator(operator);
        Users target = null;
        try {
            target = requireTargetUser(userId);
            if (newRole == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "role 不能为空");
            }
            UserRole currentRole = parseRole(target.getRoleCode());
            if (currentRole == UserRole.SYSTEM_ADMIN && newRole != UserRole.SYSTEM_ADMIN) {
                long adminCount = usersService.count(new QueryWrapper<Users>()
                        .eq("role_code", UserRole.SYSTEM_ADMIN.getCode()));
                if (adminCount <= 1) {
                    throw new BizException(CommonErrorCode.BUSINESS_ERROR, "不能移除最后一个超级管理员");
                }
                if (target.getUserId().equals(operatorUser.getUserId())) {
                    throw new BizException(CommonErrorCode.BUSINESS_ERROR, "不能降低自己的超级管理员角色");
                }
            }
            target.setRoleCode(newRole.getCode());
            target.setUpdateTime(LocalDateTime.now(TimeConstants.ZONE));
            if (!usersService.updateById(target)) {
                throw new BizException(CommonErrorCode.INTERNAL_ERROR, "更新用户角色失败");
            }
            // 角色变更只清理缓存，不删除令牌；下一次请求会从数据库重新加载新角色
            authService.evictUserCache(target.getUserId());
            publishAudit(target, operatorUser, AUDIT_OPERATION_ROLE_UPDATE, startNanos);
            return toResponse(target);
        } catch (RuntimeException ex) {
            publishFailureAudit(userId, target, operatorUser, AUDIT_OPERATION_ROLE_UPDATE, startNanos);
            throw ex;
        }
    }

    /**
     * 停用或启用用户。
     *
     * <p>停用时在同一事务内更新状态、删除全部登录令牌并清理认证缓存；启用不恢复旧令牌，
     * 用户下次 OAuth 登录重新签发。不能停用自己。
     *
     * @param userId   目标用户 ID
     * @param newStatus 目标状态
     * @param operator 当前管理员
     * @return 更新后的用户信息
     */
    @Transactional
    public AdminUserResponse updateStatus(String userId, UserStatus newStatus, AuthContext operator) {
        long startNanos = System.nanoTime();
        Users operatorUser = requireOperator(operator);
        Users target = null;
        try {
            target = requireTargetUser(userId);
            if (newStatus == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "status 不能为空");
            }
            if (target.getUserId().equals(operatorUser.getUserId())) {
                throw new BizException(CommonErrorCode.BUSINESS_ERROR, "不能停用自己");
            }
            target.setStatus(newStatus.getCode());
            target.setUpdateTime(LocalDateTime.now(TimeConstants.ZONE));
            if (!usersService.updateById(target)) {
                throw new BizException(CommonErrorCode.INTERNAL_ERROR, "更新用户状态失败");
            }
            if (newStatus == UserStatus.DISABLED) {
                // 停用即踢线：失效认证缓存并删除该用户全部 user_tokens
                authService.revokeUserSessions(target.getUserId());
            }
            publishAudit(target, operatorUser, AUDIT_OPERATION_STATUS_UPDATE, startNanos);
            return toResponse(target);
        } catch (RuntimeException ex) {
            publishFailureAudit(userId, target, operatorUser, AUDIT_OPERATION_STATUS_UPDATE, startNanos);
            throw ex;
        }
    }

    /**
     * 查询存在的目标用户。
     *
     * @param userId 用户 ID
     * @return 用户实体
     */
    private Users requireTargetUser(String userId) {
        if (!StringUtils.hasText(userId)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "userId 不能为空");
        }
        Users target = usersService.getById(userId);
        if (target == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "用户不存在");
        }
        return target;
    }

    /**
     * 校验当前操作人。
     *
     * @param operator 认证上下文
     * @return 操作人实体
     */
    private Users requireOperator(AuthContext operator) {
        if (operator == null || operator.getUser() == null
                || !StringUtils.hasText(operator.getUser().getUserId())) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return operator.getUser();
    }

    /**
     * 解析角色编码；非法或空值返回 null。
     *
     * @param roleCode 角色编码
     * @return 角色枚举
     */
    private UserRole parseRole(String roleCode) {
        if (!StringUtils.hasText(roleCode)) {
            return null;
        }
        try {
            return UserRole.fromCode(roleCode);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * 发布成功审计事件（与业务同事务）。
     *
     * @param target        目标用户
     * @param operator      操作人
     * @param operationType 操作类型
     * @param startNanos    开始时间（纳秒）
     */
    private void publishAudit(Users target, Users operator, String operationType, long startNanos) {
        auditLogWriter.write(buildAuditEvent(target, target.getUserId(), operator, operationType,
                AUDIT_STATUS_SUCCESS, startNanos));
    }

    /**
     * 写入失败审计（实现使用独立事务写入，避免随业务回滚）。
     *
     * @param userId        目标用户 ID（目标不存在时用于审计关联）
     * @param target        目标用户，可能为空
     * @param operator      操作人
     * @param operationType 操作类型
     * @param startNanos    开始时间（纳秒）
     */
    private void publishFailureAudit(String userId, Users target, Users operator, String operationType,
                                     long startNanos) {
        try {
            auditLogWriter.write(buildAuditEvent(target, userId, operator, operationType,
                    AUDIT_STATUS_FAILED, startNanos));
        } catch (RuntimeException ex) {
            // 失败审计不能再覆盖原始业务异常
            log.error("用户变更失败审计写入失败 userId={}, operationType={}", userId, operationType, ex);
        }
    }

    /**
     * 构造用户变更审计事件。
     *
     * @param target         目标用户，可能为空
     * @param fallbackUserId 目标为空时的对象 ID
     * @param operator       操作人
     * @param operationType  操作类型
     * @param status         审计状态
     * @param startNanos     开始时间（纳秒）
     * @return 审计事件
     */
    private AuditEvent buildAuditEvent(Users target, String fallbackUserId, Users operator, String operationType,
                                       String status, long startNanos) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        return AuditEvent.builder()
                .objectType(AUDIT_OBJECT_USER)
                .objectId(target != null ? target.getUserId() : fallbackUserId)
                .objectName(target != null ? displayName(target) : null)
                .operationType(operationType)
                .status(status)
                .operatorId(operator.getUserId())
                .operatorName(displayName(operator))
                .source(AUDIT_SOURCE_WEB)
                .durationMs((int) Math.min(durationMs, Integer.MAX_VALUE))
                .createTime(LocalDateTime.now(TimeConstants.ZONE))
                .build();
    }

    /**
     * 获取展示名，空值回退登录名或用户 ID。
     *
     * @param user 用户
     * @return 展示名
     */
    private String displayName(Users user) {
        if (user == null) {
            return null;
        }
        if (StringUtils.hasText(user.getName())) {
            return user.getName();
        }
        if (StringUtils.hasText(user.getLogin())) {
            return user.getLogin();
        }
        return user.getUserId();
    }

    /**
     * 用户实体转换为列表响应。
     *
     * @param user 用户实体
     * @return 列表项
     */
    private AdminUserResponse toResponse(Users user) {
        return AdminUserResponse.builder()
                .userId(user.getUserId())
                .provider(user.getProvider())
                .providerUserId(user.getProviderUserId())
                .login(user.getLogin())
                .name(user.getName())
                .email(user.getEmail())
                .role(user.getRoleCode())
                .status(user.getStatus())
                .lastLoginAt(user.getLastLoginAt())
                .lastLoginIp(user.getLastLoginIp())
                .createTime(user.getCreateTime())
                .updateTime(user.getUpdateTime())
                .build();
    }
}
