package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.iam.dto.GroupAccessKeyCreateRequest;
import com.openjiuwen.iam.dto.GroupAccessKeyCreateResponse;
import com.openjiuwen.iam.dto.GroupAccessKeyDeleteRequest;
import com.openjiuwen.iam.dto.GroupAccessKeyDeleteResponse;
import com.openjiuwen.iam.dto.GroupAccessKeyResponse;
import com.openjiuwen.iam.dto.GroupCreateRequest;
import com.openjiuwen.iam.dto.GroupDeleteRequest;
import com.openjiuwen.iam.dto.GroupDeleteResponse;
import com.openjiuwen.iam.dto.GroupDetailResponse;
import com.openjiuwen.iam.dto.GroupListItemResponse;
import com.openjiuwen.iam.dto.GroupUpdateRequest;
import com.openjiuwen.iam.entity.MarketGroupAccessKeys;
import com.openjiuwen.iam.entity.MarketGroupAssetApprovals;
import com.openjiuwen.iam.entity.MarketGroupMembers;
import com.openjiuwen.iam.entity.MarketGroupSkillGrants;
import com.openjiuwen.iam.entity.MarketGroups;
import com.openjiuwen.common.audit.AuditLogWriter;
import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.GroupApprovalStatus;
import com.openjiuwen.common.enums.GroupType;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.enums.StringCodeEnums;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.event.AuditEvent;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.security.AccessAction;
import com.openjiuwen.common.security.AccessDecision;
import com.openjiuwen.common.security.AccessEvaluator;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 群组主数据服务。
 *
 * <p>创建群组时在同一事务内写入 {@code market_groups} 与群主的 {@code market_group_members} 行；
 * 编辑、删除与访问密钥生成/删除仅群主或系统管理员可执行；删除为物理删除，并在同一事务内级联清理
 * 成员、授权、审批与访问密钥。群组详情按成员、授权、密钥与审批表实时聚合计数，并通过
 * {@link AccessEvaluator} 返回当前用户权限。群组一律私有，非成员（系统管理员除外）访问详情返回 404。
 * 编辑/删除/访问密钥生成与删除的成功、失败均通过 {@link AuditLogWriter} 写入审计，不直接访问审计表。
 */
@Service
public class GroupService {

    private static final Logger log = LoggerFactory.getLogger(GroupService.class);

    /** 当前用户真实成员关系：群主 */
    private static final String VIEWER_ROLE_OWNER = "owner";

    /** 当前用户真实成员关系：成员 */
    private static final String VIEWER_ROLE_MEMBER = "member";

    /** 审计对象类型：群组 */
    private static final String AUDIT_OBJECT_GROUP = "group";

    /** 审计操作：编辑群组 */
    private static final String AUDIT_OPERATION_UPDATE = "group.update";

    /** 审计操作：删除群组 */
    private static final String AUDIT_OPERATION_DELETE = "group.delete";

    /** 审计操作：生成群组访问密钥 */
    private static final String AUDIT_OPERATION_KEY_CREATE = "group.key.create";

    /** 审计操作：删除群组访问密钥 */
    private static final String AUDIT_OPERATION_KEY_DELETE = "group.key.delete";

    /** 审计来源：Web 页面 */
    private static final String AUDIT_SOURCE_WEB = "web";

    /** 审计状态：成功 */
    private static final String AUDIT_STATUS_SUCCESS = "success";

    /** 审计状态：失败 */
    private static final String AUDIT_STATUS_FAILED = "failed";

    /** 访问密钥列表脱敏占位符（8 个圆点） */
    private static final String KEY_MASK_PLACEHOLDER = "••••••••";

    /** 访问密钥前缀 */
    private static final String ACCESS_KEY_PREFIX = "skh_u_";

    /** 访问密钥随机部分长度：43 位 Base62 */
    private static final int ACCESS_KEY_RANDOM_LENGTH = 43;

    /** 访问密钥唯一键冲突时的最大重试次数 */
    private static final int ACCESS_KEY_MAX_ATTEMPTS = 5;

    /** 访问密钥默认名称 */
    private static final String ACCESS_KEY_DEFAULT_NAME = "群组密钥";

    /** Base62 字符集 */
    private static final String BASE62_CHARACTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    /** 安全随机数生成器，用于生成不可预测的访问密钥 */
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final MarketGroupsService marketGroupsService;

    private final MarketGroupMembersService marketGroupMembersService;

    private final MarketGroupSkillGrantsService marketGroupSkillGrantsService;

    private final MarketGroupAccessKeysService marketGroupAccessKeysService;

    private final MarketGroupAssetApprovalsService marketGroupAssetApprovalsService;

    private final UsersService usersService;

    private final AccessEvaluator accessEvaluator;

    private final AuditLogWriter auditLogWriter;

    /**
     * 构造群组主数据服务。
     *
     * @param marketGroupsService                群组表级服务
     * @param marketGroupMembersService          群组成员表级服务
     * @param marketGroupSkillGrantsService      群组授权表级服务
     * @param marketGroupAccessKeysService       群组访问密钥表级服务
     * @param marketGroupAssetApprovalsService   群组资产审批表级服务
     * @param usersService                       共享用户表级服务
     * @param accessEvaluator                    资源访问判定引擎
     * @param auditLogWriter                     审计日志写入服务
     */
    @Autowired
    public GroupService(MarketGroupsService marketGroupsService,
                        MarketGroupMembersService marketGroupMembersService,
                        MarketGroupSkillGrantsService marketGroupSkillGrantsService,
                        MarketGroupAccessKeysService marketGroupAccessKeysService,
                        MarketGroupAssetApprovalsService marketGroupAssetApprovalsService,
                        UsersService usersService,
                        AccessEvaluator accessEvaluator,
                        AuditLogWriter auditLogWriter) {
        this.marketGroupsService = marketGroupsService;
        this.marketGroupMembersService = marketGroupMembersService;
        this.marketGroupSkillGrantsService = marketGroupSkillGrantsService;
        this.marketGroupAccessKeysService = marketGroupAccessKeysService;
        this.marketGroupAssetApprovalsService = marketGroupAssetApprovalsService;
        this.usersService = usersService;
        this.accessEvaluator = accessEvaluator;
        this.auditLogWriter = auditLogWriter;
    }

    /**
     * 兼容旧调用方的构造器，不写审计；Spring 注入使用上面的完整构造器。
     *
     * @param marketGroupsService                群组表级服务
     * @param marketGroupMembersService          群组成员表级服务
     * @param marketGroupSkillGrantsService      群组授权表级服务
     * @param marketGroupAccessKeysService       群组访问密钥表级服务
     * @param marketGroupAssetApprovalsService   群组资产审批表级服务
     * @param usersService                       共享用户表级服务
     * @param accessEvaluator                    资源访问判定引擎
     */
    public GroupService(MarketGroupsService marketGroupsService,
                        MarketGroupMembersService marketGroupMembersService,
                        MarketGroupSkillGrantsService marketGroupSkillGrantsService,
                        MarketGroupAccessKeysService marketGroupAccessKeysService,
                        MarketGroupAssetApprovalsService marketGroupAssetApprovalsService,
                        UsersService usersService,
                        AccessEvaluator accessEvaluator) {
        this(marketGroupsService, marketGroupMembersService, marketGroupSkillGrantsService,
                marketGroupAccessKeysService, marketGroupAssetApprovalsService, usersService,
                accessEvaluator, event -> {
                    // 兼容构造器不参与审计写入
                });
    }

    /**
     * 创建群组并自动写入群主成员行。
     *
     * @param request   创建请求
     * @param principal 当前登录主体
     * @return 群组详情（含计数与当前用户权限）
     */
    @Transactional
    public GroupDetailResponse createGroup(GroupCreateRequest request, AccessPrincipal principal) {
        String userId = requireUserId(principal);
        if (!principal.hasPermission(RolePermissions.GROUP_MANAGE)) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
        }
        String name = normalizeName(request.getName());
        String description = normalizeDescription(request.getDescription());
        GroupType groupType = request.getGroupType() == null ? GroupType.USER : request.getGroupType();
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);

        MarketGroups group = MarketGroups.builder()
                .name(name)
                .description(description)
                .ownerId(userId)
                .groupType(groupType.getCode())
                .createTime(now)
                .updateTime(now)
                .build();
        if (!marketGroupsService.save(group)) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "创建群组失败");
        }
        if (!StringUtils.hasText(group.getGroupId())) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "创建群组失败");
        }

        MarketGroupMembers ownerMember = MarketGroupMembers.builder()
                .groupId(group.getGroupId())
                .userId(userId)
                .createTime(now)
                .build();
        if (!marketGroupMembersService.save(ownerMember)) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "写入群主成员失败");
        }
        return toResponse(group, VIEWER_ROLE_OWNER, true, 1L, 0L, 0L, 0L, 0L);
    }

    /**
     * 编辑群组。
     *
     * <p>仅群主或系统管理员可操作，通过 {@link AccessEvaluator} 的 MANAGE 动作统一判定：
     * 成员返回 403，非成员返回 404。name、description、groupType 均可选，未传字段保持原值；
     * description 传空字符串表示清空。成功或失败均通过 {@link AuditLogWriter} 写入审计，
     * 成功审计与更新操作在同一事务内。
     *
     * @param request   编辑请求
     * @param principal 当前登录主体
     * @return 更新后的群组详情（含计数与当前用户权限）
     */
    @Transactional
    public GroupDetailResponse updateGroup(GroupUpdateRequest request, AccessPrincipal principal) {
        long startNanos = System.nanoTime();
        String groupId = request == null ? null : request.getGroupId();
        MarketGroups group = null;
        try {
            requireUserId(principal);
            if (request == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
            }
            if (!StringUtils.hasText(groupId)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "groupId 不能为空");
            }
            if (request.getName() == null && request.getDescription() == null
                    && request.getGroupType() == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID,
                        "至少需要修改 name、description 或 groupType 中的一项");
            }
            AccessDecision manageDecision = accessEvaluator.decide(principal, AccessAction.MANAGE,
                    AccessResource.group(groupId));
            manageDecision.throwIfDenied();

            group = marketGroupsService.getById(groupId);
            if (group == null) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "群组不存在");
            }
            // 仅覆盖本次传入的字段，未传字段保持原值；description 传空字符串时转为 null 清空
            String name = request.getName() == null ? group.getName() : normalizeName(request.getName());
            String description = request.getDescription() == null
                    ? group.getDescription() : normalizeDescription(request.getDescription());
            String groupType = request.getGroupType() == null
                    ? group.getGroupType() : request.getGroupType().getCode();
            if (!StringUtils.hasText(groupType)) {
                groupType = GroupType.USER.getCode();
            }
            LocalDateTime updateTime = LocalDateTime.now(TimeConstants.ZONE);
            // 使用 UpdateWrapper 显式 set，保证描述传空字符串时能把列更新为 NULL；
            // updateById 默认忽略 null 字段，无法清空可空列
            LambdaUpdateWrapper<MarketGroups> updateWrapper = new LambdaUpdateWrapper<>();
            updateWrapper.eq(MarketGroups::getGroupId, groupId)
                    .set(MarketGroups::getName, name)
                    .set(MarketGroups::getDescription, description)
                    .set(MarketGroups::getGroupType, groupType)
                    .set(MarketGroups::getUpdateTime, updateTime);
            if (!marketGroupsService.update(updateWrapper)) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "群组不存在");
            }
            // 同步内存实体，供审计与后续响应构造使用
            group.setName(name);
            group.setDescription(description);
            group.setGroupType(groupType);
            group.setUpdateTime(updateTime);
            publishSuccessAudit(AUDIT_OPERATION_UPDATE, group, principal, startNanos);
            return getGroup(groupId, principal);
        } catch (RuntimeException ex) {
            publishFailureAudit(AUDIT_OPERATION_UPDATE, groupId,
                    group == null ? null : group.getName(), principal, startNanos);
            throw ex;
        }
    }

    /**
     * 物理删除群组并级联删除成员、授权、审批与访问密钥。
     *
     * <p>仅群主或系统管理员可操作；删除前先通过 {@link AccessEvaluator} 判定 MANAGE，
     * 再按 {@code group_id} 依次清理四张子表，最后删除群组本身，全部操作在同一事务内。
     * 成功审计与删除操作同事务，失败审计使用独立事务，避免随业务回滚。
     *
     * @param request   删除请求
     * @param principal 当前登录主体
     * @return 已删除的群组 ID
     */
    @Transactional
    public GroupDeleteResponse deleteGroup(GroupDeleteRequest request, AccessPrincipal principal) {
        long startNanos = System.nanoTime();
        String groupId = request == null ? null : request.getGroupId();
        MarketGroups group = null;
        try {
            requireUserId(principal);
            if (request == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
            }
            if (!StringUtils.hasText(groupId)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "groupId 不能为空");
            }
            AccessDecision manageDecision = accessEvaluator.decide(principal, AccessAction.MANAGE,
                    AccessResource.group(groupId));
            manageDecision.throwIfDenied();

            group = marketGroupsService.getById(groupId);
            if (group == null) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "群组不存在");
            }
            // 先清理子表再删主表，避免级联数据残留；四张表均以 group_id 关联
            marketGroupMembersService.remove(new QueryWrapper<MarketGroupMembers>()
                    .eq("group_id", groupId));
            marketGroupSkillGrantsService.remove(new QueryWrapper<MarketGroupSkillGrants>()
                    .eq("group_id", groupId));
            marketGroupAssetApprovalsService.remove(new QueryWrapper<MarketGroupAssetApprovals>()
                    .eq("group_id", groupId));
            marketGroupAccessKeysService.remove(new QueryWrapper<MarketGroupAccessKeys>()
                    .eq("group_id", groupId));
            if (!marketGroupsService.removeById(groupId)) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "群组不存在");
            }
            publishSuccessAudit(AUDIT_OPERATION_DELETE, group, principal, startNanos);
            return GroupDeleteResponse.builder().groupId(groupId).build();
        } catch (RuntimeException ex) {
            publishFailureAudit(AUDIT_OPERATION_DELETE, groupId,
                    group == null ? null : group.getName(), principal, startNanos);
            throw ex;
        }
    }

    /**
     * 分页查询当前用户可见的群组。
     *
     * <p>普通用户按 {@code scope} 查询我加入的（含我创建的）或我管理的群组；系统管理员可查看全部群组。
     * 支持按 group_type 与关键词筛选，列表项返回成员数与授权数概要。
     *
     * @param scope     查询范围：mine（我加入的）/ managed（我管理的）；为空按 mine
     * @param groupType 群组类型编码：app / agent / user；为空不过滤
     * @param keyword   名称/描述关键词；为空不过滤
     * @param pageNum   页码
     * @param pageSize  每页条数
     * @param principal 当前登录主体
     * @return 群组分页结果
     */
    public PageResult<GroupListItemResponse> listGroups(String scope, String groupType, String keyword,
                                                        Long pageNum, Long pageSize, AccessPrincipal principal) {
        String userId = requireUserId(principal);
        String normalizedScope = normalizeScope(scope);
        GroupType normalizedGroupType = parseGroupType(groupType);
        String normalizedKeyword = normalizeKeyword(keyword);
        long normalizedPageNum = PaginationConstants.normalizePageNum(pageNum);
        long normalizedPageSize = PaginationConstants.normalizePageSize(pageSize);

        QueryWrapper<MarketGroups> wrapper = new QueryWrapper<>();
        if (normalizedGroupType != null) {
            wrapper.eq("group_type", normalizedGroupType.getCode());
        }
        if (normalizedKeyword != null) {
            wrapper.and(w -> w.like("name", normalizedKeyword).or().like("description", normalizedKeyword));
        }
        if (!principal.isSystemAdmin()) {
            if ("managed".equals(normalizedScope)) {
                wrapper.eq("owner_id", userId);
            } else {
                List<String> memberGroupIds = listMemberGroupIds(userId);
                if (memberGroupIds.isEmpty()) {
                    wrapper.eq("owner_id", userId);
                } else {
                    wrapper.and(w -> w.eq("owner_id", userId).or().in("group_id", memberGroupIds));
                }
            }
        }
        wrapper.orderByDesc("update_time").orderByDesc("group_id");

        Page<MarketGroups> page = new Page<>(normalizedPageNum, normalizedPageSize);
        Page<MarketGroups> result = marketGroupsService.page(page, wrapper);
        if (result == null) {
            return PageResult.empty(normalizedPageNum, normalizedPageSize);
        }
        List<MarketGroups> groups = result.getRecords();
        List<GroupListItemResponse> records = groups == null || groups.isEmpty()
                ? Collections.emptyList()
                : groups.stream().map(group -> toListItem(group, principal, userId)).toList();
        return PageResult.of(records, result.getTotal(), normalizedPageNum, normalizedPageSize);
    }

    /**
     * 查询群组详情。
     *
     * @param groupId   群组 ID
     * @param principal 当前登录主体
     * @return 群组详情（含计数与当前用户权限）
     */
    public GroupDetailResponse getGroup(String groupId, AccessPrincipal principal) {
        String userId = requireUserId(principal);
        AccessDecision viewDecision = accessEvaluator.decide(principal, AccessAction.VIEW,
                AccessResource.group(groupId));
        viewDecision.throwIfDenied();

        MarketGroups group = marketGroupsService.getById(groupId);
        if (group == null) {
            throw new BizException(CommonErrorCode.NOT_FOUND, "群组不存在");
        }
        boolean owner = group.getOwnerId() != null && group.getOwnerId().equals(userId);
        boolean member = owner || marketGroupMembersService.count(new QueryWrapper<MarketGroupMembers>()
                .eq("group_id", groupId)
                .eq("user_id", userId)) > 0;
        AccessDecision manageDecision = accessEvaluator.decide(principal, AccessAction.MANAGE,
                AccessResource.group(groupId));
        String viewerRole = owner ? VIEWER_ROLE_OWNER : member ? VIEWER_ROLE_MEMBER : null;

        long memberCount = marketGroupMembersService.count(new QueryWrapper<MarketGroupMembers>()
                .eq("group_id", groupId));
        long grantCount = marketGroupSkillGrantsService.count(new QueryWrapper<MarketGroupSkillGrants>()
                .eq("group_id", groupId));
        long keyCount = marketGroupAccessKeysService.count(new QueryWrapper<MarketGroupAccessKeys>()
                .eq("group_id", groupId));
        long approvalCount = marketGroupAssetApprovalsService.count(new QueryWrapper<MarketGroupAssetApprovals>()
                .eq("group_id", groupId));
        long pendingApprovalCount = marketGroupAssetApprovalsService.count(
                new QueryWrapper<MarketGroupAssetApprovals>()
                        .eq("group_id", groupId)
                        .eq("status", GroupApprovalStatus.PENDING.getCode()));
        return toResponse(group, viewerRole, manageDecision.isAllowed(), memberCount, grantCount, keyCount,
                approvalCount, pendingApprovalCount);
    }

    /**
     * 查询群组访问密钥列表。
     *
     * <p>通过 {@link AccessEvaluator} 的 VIEW 动作判定可见性：群主、群成员与系统管理员可查看，
     * 非成员返回 404。密钥为群组级、不绑定成员，列表只返回脱敏后的密钥值（前 8 后 4），
     * 不返回完整明文；按创建时间倒序排列。
     *
     * @param groupId   群组 ID
     * @param principal 当前登录主体
     * @return 脱敏后的访问密钥列表
     */
    public List<GroupAccessKeyResponse> listAccessKeys(String groupId, AccessPrincipal principal) {
        requireUserId(principal);
        if (!StringUtils.hasText(groupId)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "groupId 不能为空");
        }
        AccessDecision viewDecision = accessEvaluator.decide(principal, AccessAction.VIEW,
                AccessResource.group(groupId));
        viewDecision.throwIfDenied();

        List<MarketGroupAccessKeys> keys = marketGroupAccessKeysService.list(
                new QueryWrapper<MarketGroupAccessKeys>()
                        .eq("group_id", groupId)
                        .orderByDesc("create_time")
                        .orderByDesc("access_key_id"));
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyList();
        }
        // 批量查询创建人，避免列表逐条查用户表；创建人不存在时回退用户 ID
        Set<String> creatorIds = new LinkedHashSet<>();
        for (MarketGroupAccessKeys key : keys) {
            if (StringUtils.hasText(key.getCreatedBy())) {
                creatorIds.add(key.getCreatedBy());
            }
        }
        List<Users> creators = creatorIds.isEmpty()
                ? Collections.emptyList() : usersService.listByIds(creatorIds);
        Map<String, Users> creatorMap = new HashMap<>();
        if (creators != null) {
            for (Users creator : creators) {
                if (creator != null && StringUtils.hasText(creator.getUserId())) {
                    creatorMap.put(creator.getUserId(), creator);
                }
            }
        }
        return keys.stream().map(key -> {
            String createdBy = key.getCreatedBy();
            return GroupAccessKeyResponse.builder()
                    .accessKeyId(key.getAccessKeyId())
                    .keyValue(maskKeyValue(key.getKeyValue()))
                    .name(key.getName())
                    .createdBy(createdBy)
                    .createdByName(resolveDisplayName(creatorMap.get(createdBy), createdBy))
                    .lastUsedAt(key.getLastUsedAt())
                    .createTime(key.getCreateTime())
                    .build();
        }).toList();
    }

    /**
     * 生成群组访问密钥。
     *
     * <p>仅群主或系统管理员可操作（{@link AccessEvaluator} MANAGE 判定），群成员返回 403、
     * 非成员返回 404。密钥由 {@code skh_u_} 前缀 + 43 位 Base62 随机字符组成；数据库唯一键
     * {@code uk_key_value} 冲突时最多重试 5 次。完整明文仅在本响应中返回一次，落库时同时保存明文
     * 供后续鉴权使用；成功/失败均通过 {@link AuditLogWriter} 写入 {@code group.key.create} 审计。
     *
     * @param request   创建请求
     * @param principal 当前登录主体
     * @return 创建结果（含完整明文一次）
     */
    @Transactional
    public GroupAccessKeyCreateResponse createAccessKey(GroupAccessKeyCreateRequest request,
                                                        AccessPrincipal principal) {
        long startNanos = System.nanoTime();
        String groupId = request == null ? null : request.getGroupId();
        MarketGroups group = null;
        try {
            String userId = requireUserId(principal);
            if (request == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
            }
            if (!StringUtils.hasText(groupId)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "groupId 不能为空");
            }
            String name = normalizeAccessKeyName(request.getName());
            AccessDecision manageDecision = accessEvaluator.decide(principal, AccessAction.MANAGE,
                    AccessResource.group(groupId));
            manageDecision.throwIfDenied();

            group = marketGroupsService.getById(groupId);
            if (group == null) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "群组不存在");
            }
            MarketGroupAccessKeys saved = saveAccessKeyWithRetry(groupId, name, userId);
            publishSuccessAudit(AUDIT_OPERATION_KEY_CREATE, group, principal, startNanos);
            return GroupAccessKeyCreateResponse.builder()
                    .accessKeyId(saved.getAccessKeyId())
                    .keyValue(saved.getKeyValue())
                    .name(saved.getName())
                    .createdBy(saved.getCreatedBy())
                    .createdByName(resolveOperatorName(principal))
                    .lastUsedAt(saved.getLastUsedAt())
                    .createTime(saved.getCreateTime())
                    .build();
        } catch (RuntimeException ex) {
            publishFailureAudit(AUDIT_OPERATION_KEY_CREATE, groupId,
                    group == null ? null : group.getName(), principal, startNanos);
            throw ex;
        }
    }

    /**
     * 删除群组访问密钥。
     *
     * <p>仅群主或系统管理员可操作（{@link AccessEvaluator} MANAGE 判定）。按群组 ID + 密钥 ID
     * 定位密钥，避免跨群组误删；密钥不存在时按幂等成功返回，不写成功审计。实际删除后立即失效
     * （其鉴权解析只按数据库行判断），并写入 {@code group.key.delete} 审计。
     *
     * @param request   删除请求
     * @param principal 当前登录主体
     * @return 删除结果
     */
    @Transactional
    public GroupAccessKeyDeleteResponse deleteAccessKey(GroupAccessKeyDeleteRequest request,
                                                        AccessPrincipal principal) {
        long startNanos = System.nanoTime();
        String groupId = request == null ? null : request.getGroupId();
        String accessKeyId = request == null ? null : request.getAccessKeyId();
        MarketGroups group = null;
        try {
            requireUserId(principal);
            if (request == null) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
            }
            if (!StringUtils.hasText(groupId)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "groupId 不能为空");
            }
            if (!StringUtils.hasText(accessKeyId)) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "accessKeyId 不能为空");
            }
            AccessDecision manageDecision = accessEvaluator.decide(principal, AccessAction.MANAGE,
                    AccessResource.group(groupId));
            manageDecision.throwIfDenied();

            group = marketGroupsService.getById(groupId);
            if (group == null) {
                throw new BizException(CommonErrorCode.NOT_FOUND, "群组不存在");
            }
            MarketGroupAccessKeys key = marketGroupAccessKeysService.getOne(
                    new QueryWrapper<MarketGroupAccessKeys>()
                            .eq("access_key_id", accessKeyId)
                            .eq("group_id", groupId));
            if (key != null) {
                // 删除即撤销：后续密钥鉴权按行是否存在判断；删除不存在时按幂等成功处理
                marketGroupAccessKeysService.removeById(accessKeyId);
                publishSuccessAudit(AUDIT_OPERATION_KEY_DELETE, group, principal, startNanos);
            }
            return GroupAccessKeyDeleteResponse.builder()
                    .groupId(groupId)
                    .accessKeyId(accessKeyId)
                    .build();
        } catch (RuntimeException ex) {
            publishFailureAudit(AUDIT_OPERATION_KEY_DELETE, groupId,
                    group == null ? null : group.getName(), principal, startNanos);
            throw ex;
        }
    }

    /**
     * 查询当前用户成员关系对应的群组 ID。
     *
     * @param userId 用户 ID
     * @return 去重后的群组 ID 列表
     */
    private List<String> listMemberGroupIds(String userId) {
        List<MarketGroupMembers> members = marketGroupMembersService.list(
                new QueryWrapper<MarketGroupMembers>()
                        .select("group_id")
                        .eq("user_id", userId));
        if (members == null || members.isEmpty()) {
            return Collections.emptyList();
        }
        return members.stream()
                .map(MarketGroupMembers::getGroupId)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
    }

    /**
     * 构造群组列表项。
     *
     * @param group     群组
     * @param principal 当前登录主体
     * @param userId    当前用户 ID
     * @return 列表项
     */
    private GroupListItemResponse toListItem(MarketGroups group, AccessPrincipal principal, String userId) {
        boolean owner = group.getOwnerId() != null && group.getOwnerId().equals(userId);
        boolean member = owner || marketGroupMembersService.count(new QueryWrapper<MarketGroupMembers>()
                .eq("group_id", group.getGroupId())
                .eq("user_id", userId)) > 0;
        AccessDecision manageDecision = accessEvaluator.decide(principal, AccessAction.MANAGE,
                AccessResource.group(group.getGroupId()));
        String viewerRole = owner ? VIEWER_ROLE_OWNER : member ? VIEWER_ROLE_MEMBER : null;
        long memberCount = marketGroupMembersService.count(new QueryWrapper<MarketGroupMembers>()
                .eq("group_id", group.getGroupId()));
        long grantCount = marketGroupSkillGrantsService.count(new QueryWrapper<MarketGroupSkillGrants>()
                .eq("group_id", group.getGroupId()));

        return GroupListItemResponse.builder()
                .groupId(group.getGroupId())
                .name(group.getName())
                .description(group.getDescription())
                .ownerId(group.getOwnerId())
                .ownerName(resolveOwnerName(group.getOwnerId()))
                .groupType(group.getGroupType())
                .memberCount(memberCount)
                .grantCount(grantCount)
                .viewerRole(viewerRole)
                .viewerCanManage(manageDecision.isAllowed())
                .createTime(group.getCreateTime())
                .updateTime(group.getUpdateTime())
                .build();
    }

    /**
     * 规范化查询范围。
     *
     * @param rawScope 原始查询范围
     * @return mine / managed
     */
    private String normalizeScope(String rawScope) {
        if (!StringUtils.hasText(rawScope)) {
            return "mine";
        }
        String scope = rawScope.trim().toLowerCase(Locale.ROOT);
        return switch (scope) {
            case "mine", "joined", "member" -> "mine";
            case "managed", "manage", "owner" -> "managed";
            default -> throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "scope 只能为 mine 或 managed");
        };
    }

    /**
     * 解析群组类型。
     *
     * @param rawGroupType 原始群组类型编码
     * @return 群组类型；为空返回 null
     */
    private GroupType parseGroupType(String rawGroupType) {
        if (!StringUtils.hasText(rawGroupType)) {
            return null;
        }
        String code = rawGroupType.trim().toLowerCase(Locale.ROOT);
        GroupType groupType = StringCodeEnums.fromCodeOrNull(GroupType.class, code);
        if (groupType == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID,
                    "group_type 只能为 app、agent 或 user");
        }
        return groupType;
    }

    /**
     * 规范化关键词。
     *
     * @param rawKeyword 原始关键词
     * @return 去除首尾空白后的关键词；空白返回 null
     */
    private String normalizeKeyword(String rawKeyword) {
        if (rawKeyword == null) {
            return null;
        }
        String keyword = rawKeyword.trim();
        if (keyword.length() > 128) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "关键词长度不能超过 128");
        }
        return keyword.isEmpty() ? null : keyword;
    }

    /**
     * 校验当前登录主体。
     *
     * @param principal 访问主体
     * @return 已校验的用户 ID
     */
    private String requireUserId(AccessPrincipal principal) {
        if (principal == null || !principal.isUser() || !StringUtils.hasText(principal.getUserId())) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        return principal.getUserId();
    }

    /**
     * 规范化群组名称。
     *
     * @param rawName 原始名称
     * @return 去除首尾空白后的名称
     */
    private String normalizeName(String rawName) {
        if (!StringUtils.hasText(rawName)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "群组名称不能为空");
        }
        String name = rawName.trim();
        if (name.length() > 128) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "群组名称长度不能超过 128");
        }
        return name;
    }

    /**
     * 规范化群组描述。
     *
     * @param rawDescription 原始描述
     * @return 去除首尾空白后的描述；空白字符串转为 null
     */
    private String normalizeDescription(String rawDescription) {
        if (rawDescription == null) {
            return null;
        }
        String description = rawDescription.trim();
        if (description.length() > 4096) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "群组描述长度不能超过 4096");
        }
        return description.isEmpty() ? null : description;
    }

    /**
     * 构造群组详情响应。
     *
     * @param group                群组
     * @param viewerRole           当前用户真实群组关系
     * @param viewerCanManage      当前用户是否可管理
     * @param memberCount          成员数量
     * @param grantCount           授权数量
     * @param keyCount             密钥数量
     * @param approvalCount        审批总数
     * @param pendingApprovalCount 待审批数量
     * @return 群组详情
     */
    private GroupDetailResponse toResponse(MarketGroups group, String viewerRole, boolean viewerCanManage,
                                           long memberCount, long grantCount, long keyCount,
                                           long approvalCount, long pendingApprovalCount) {
        return GroupDetailResponse.builder()
                .groupId(group.getGroupId())
                .name(group.getName())
                .description(group.getDescription())
                .ownerId(group.getOwnerId())
                .ownerName(resolveOwnerName(group.getOwnerId()))
                .groupType(group.getGroupType())
                .memberCount(memberCount)
                .grantCount(grantCount)
                .keyCount(keyCount)
                .approvalCount(approvalCount)
                .pendingApprovalCount(pendingApprovalCount)
                .viewerRole(viewerRole)
                .viewerCanManage(viewerCanManage)
                .createTime(group.getCreateTime())
                .updateTime(group.getUpdateTime())
                .build();
    }

    /**
     * 写入成功审计（与业务同事务）。
     *
     * @param operationType 操作类型
     * @param group         被操作的群组
     * @param principal     操作主体
     * @param startNanos    开始时间（纳秒）
     */
    private void publishSuccessAudit(String operationType, MarketGroups group, AccessPrincipal principal,
                                     long startNanos) {
        auditLogWriter.write(buildAuditEvent(operationType, group.getGroupId(), group.getName(), principal,
                AUDIT_STATUS_SUCCESS, startNanos));
    }

    /**
     * 写入失败审计（由治理模块以独立事务落库，不随业务回滚）。
     *
     * @param operationType 操作类型
     * @param groupId       群组 ID（目标不存在时仍用于审计关联）
     * @param groupName     群组名称，可能为空
     * @param principal     操作主体
     * @param startNanos    开始时间（纳秒）
     */
    private void publishFailureAudit(String operationType, String groupId, String groupName,
                                     AccessPrincipal principal, long startNanos) {
        try {
            auditLogWriter.write(buildAuditEvent(operationType, groupId, groupName, principal,
                    AUDIT_STATUS_FAILED, startNanos));
        } catch (RuntimeException ex) {
            // 失败审计不能再覆盖原始业务异常
            log.error("群组操作失败审计写入失败 groupId={}, operationType={}", groupId, operationType, ex);
        }
    }

    /**
     * 构造群组操作审计事件。
     *
     * @param operationType 操作类型
     * @param groupId       群组 ID
     * @param groupName     群组名称
     * @param principal     操作主体
     * @param status        审计状态
     * @param startNanos    开始时间（纳秒）
     * @return 审计事件
     */
    private AuditEvent buildAuditEvent(String operationType, String groupId, String groupName,
                                       AccessPrincipal principal, String status, long startNanos) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        return AuditEvent.builder()
                .objectType(AUDIT_OBJECT_GROUP)
                .objectId(groupId)
                .objectName(groupName)
                .operationType(operationType)
                .status(status)
                .operatorId(principal == null ? null : principal.getUserId())
                .operatorName(resolveOperatorName(principal))
                .source(AUDIT_SOURCE_WEB)
                .durationMs((int) Math.min(durationMs, Integer.MAX_VALUE))
                .createTime(LocalDateTime.now(TimeConstants.ZONE))
                .build();
    }

    /**
     * 解析操作人显示名；优先显示名，其次登录名，最后回退用户 ID。
     *
     * @param principal 操作主体
     * @return 操作人显示名；匿名主体返回 null
     */
    private String resolveOperatorName(AccessPrincipal principal) {
        if (principal == null) {
            return null;
        }
        if (StringUtils.hasText(principal.getName())) {
            return principal.getName();
        }
        if (StringUtils.hasText(principal.getLogin())) {
            return principal.getLogin();
        }
        return principal.getUserId();
    }

    /**
     * 查询群主显示名；用户不存在时回退用户 ID。
     *
     * @param ownerId 群主用户 ID
     * @return 展示名
     */
    private String resolveOwnerName(String ownerId) {
        if (!StringUtils.hasText(ownerId)) {
            return null;
        }
        return resolveDisplayName(usersService.getById(ownerId), ownerId);
    }

    /**
     * 解析用户显示名；优先显示名，其次登录名，最后回退用户 ID。
     *
     * @param user       用户，可为空
     * @param fallbackId 回退用户 ID，可为空
     * @return 展示名
     */
    private String resolveDisplayName(Users user, String fallbackId) {
        if (user == null) {
            return StringUtils.hasText(fallbackId) ? fallbackId : null;
        }
        if (StringUtils.hasText(user.getName())) {
            return user.getName();
        }
        if (StringUtils.hasText(user.getLogin())) {
            return user.getLogin();
        }
        return StringUtils.hasText(fallbackId) ? fallbackId : user.getUserId();
    }

    /**
     * 对访问密钥明文脱敏：长值保留前 8 位与后 4 位，中间以 8 个圆点替代；
     * 短值全部打码，避免列表泄露可用密钥。
     *
     * @param keyValue 密钥明文
     * @return 脱敏后的密钥值；null 返回 null
     */
    private String maskKeyValue(String keyValue) {
        if (!StringUtils.hasText(keyValue)) {
            return null;
        }
        if (keyValue.length() <= 12) {
            return KEY_MASK_PLACEHOLDER;
        }
        return keyValue.substring(0, 8) + KEY_MASK_PLACEHOLDER
                + keyValue.substring(keyValue.length() - 4);
    }

    /**
     * 规范化访问密钥名称；空白时使用默认名称。
     *
     * @param rawName 原始名称
     * @return 去除首尾空白后的名称，空值返回默认名称
     */
    private String normalizeAccessKeyName(String rawName) {
        if (!StringUtils.hasText(rawName)) {
            return ACCESS_KEY_DEFAULT_NAME;
        }
        String name = rawName.trim();
        if (name.length() > 128) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "密钥名称长度不能超过 128");
        }
        return name;
    }

    /**
     * 生成并保存访问密钥，{@code uk_key_value} 唯一键冲突时最多重试 5 次。
     *
     * @param groupId 群组 ID
     * @param name    密钥名称
     * @param userId  创建人用户 ID
     * @return 已保存的密钥实体
     */
    private MarketGroupAccessKeys saveAccessKeyWithRetry(String groupId, String name, String userId) {
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        for (int attempt = 1; attempt <= ACCESS_KEY_MAX_ATTEMPTS; attempt++) {
            MarketGroupAccessKeys key = MarketGroupAccessKeys.builder()
                    .groupId(groupId)
                    .name(name)
                    .keyValue(generateAccessKeyValue())
                    .createdBy(userId)
                    .createTime(now)
                    .build();
            try {
                if (!marketGroupAccessKeysService.save(key)
                        || !StringUtils.hasText(key.getAccessKeyId())) {
                    throw new BizException(CommonErrorCode.INTERNAL_ERROR, "生成访问密钥失败");
                }
                return key;
            } catch (DuplicateKeyException ex) {
                // uk_key_value 冲突时重新生成，达到上限后返回失败
                if (attempt >= ACCESS_KEY_MAX_ATTEMPTS) {
                    throw new BizException(CommonErrorCode.INTERNAL_ERROR, "生成访问密钥失败，请重试");
                }
            }
        }
        throw new BizException(CommonErrorCode.INTERNAL_ERROR, "生成访问密钥失败");
    }

    /**
     * 生成 {@code skh_u_} 前缀 + 43 位 Base62 随机字符的访问密钥。
     *
     * @return 完整密钥明文
     */
    private String generateAccessKeyValue() {
        StringBuilder builder = new StringBuilder(ACCESS_KEY_PREFIX.length() + ACCESS_KEY_RANDOM_LENGTH);
        builder.append(ACCESS_KEY_PREFIX);
        for (int i = 0; i < ACCESS_KEY_RANDOM_LENGTH; i++) {
            builder.append(BASE62_CHARACTERS.charAt(SECURE_RANDOM.nextInt(BASE62_CHARACTERS.length())));
        }
        return builder.toString();
    }
}
