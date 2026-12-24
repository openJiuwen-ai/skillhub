package com.openjiuwen.iam.controller;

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
import com.openjiuwen.iam.service.GroupService;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessPrincipalHolder;
import com.openjiuwen.common.security.RequireLogin;
import com.openjiuwen.common.security.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 群组主数据管理接口。
 *
 * <p>群组一律私有：创建者自动成为群主并写入成员行；详情接口返回群组基础信息、成员/授权/密钥/审批计数
 * 与当前用户权限，非成员访问由资源级 {@code AccessEvaluator} 统一返回 404。
 */
@RestController
@RequestMapping("/groups")
public class GroupController {

    private final GroupService groupService;

    /**
     * 构造群组 Controller。
     *
     * @param groupService 群组主数据服务
     */
    public GroupController(GroupService groupService) {
        this.groupService = groupService;
    }

    /**
     * 创建群组。
     *
     * <p>校验名称与 group_type，写群组并自动写入群主成员行；当前用户自动成为群主。
     *
     * @param body    创建请求
     * @param request HTTP 请求
     * @return 群组详情（含计数与当前用户权限）
     */
    @RequirePermission(RolePermissions.GROUP_MANAGE)
    @PostMapping("/create")
    public Result<GroupDetailResponse> create(@Valid @RequestBody GroupCreateRequest body,
                                              HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(groupService.createGroup(body, principal));
    }

    /**
     * 编辑群组。
     *
     * <p>仅群主或系统管理员可调用；请求体通过 groupId 指定群组，name、description、groupType
     * 均可选，未传字段保持原值。成功/失败均写入审计，成功返回更新后的群组详情。
     *
     * @param body    编辑请求
     * @param request HTTP 请求
     * @return 更新后的群组详情
     */
    @RequirePermission(RolePermissions.GROUP_MANAGE)
    @PostMapping("/update")
    public Result<GroupDetailResponse> update(@Valid @RequestBody GroupUpdateRequest body,
                                              HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(groupService.updateGroup(body, principal));
    }

    /**
     * 删除群组。
     *
     * <p>仅群主或系统管理员可调用；物理删除群组并级联删除成员、授权、审批与访问密钥，
     * 成功/失败均写入审计。
     *
     * @param body    删除请求
     * @param request HTTP 请求
     * @return 已删除的群组 ID
     */
    @RequirePermission(RolePermissions.GROUP_MANAGE)
    @PostMapping("/delete")
    public Result<GroupDeleteResponse> delete(@Valid @RequestBody GroupDeleteRequest body,
                                              HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(groupService.deleteGroup(body, principal));
    }

    /**
     * 查询当前用户可见的群组列表。
     *
     * <p>普通用户按 scope 查询我加入的或我管理的群组，支持按 group_type、关键词筛选与分页；
     * 系统管理员可查看全部群组。列表项包含成员数、授权数、群主与当前用户权限。
     *
     * @param scope        查询范围：mine / managed；兼容 tab、role（owner/member）别名
     * @param tab          查询范围别名
     * @param role         查询范围别名
     * @param groupType    群组类型：app / agent / user（兼容 groupType、group_type）
     * @param groupTypeCamel 群组类型别名
     * @param keyword      名称/描述关键词
     * @param pageNum      页码
     * @param pageSize     每页条数
     * @param page         页码别名
     * @param pageSizeSnake 每页条数别名
     * @param request      HTTP 请求
     * @return 群组分页结果
     */
    @RequireLogin
    @GetMapping
    public Result<PageResult<GroupListItemResponse>> list(
            @RequestParam(value = "scope", required = false) String scope,
            @RequestParam(value = "tab", required = false) String tab,
            @RequestParam(value = "role", required = false) String role,
            @RequestParam(value = "group_type", required = false) String groupType,
            @RequestParam(value = "groupType", required = false) String groupTypeCamel,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "pageNum", required = false) Long pageNum,
            @RequestParam(value = "pageSize", required = false) Long pageSize,
            @RequestParam(value = "page", required = false) Long page,
            @RequestParam(value = "page_size", required = false) Long pageSizeSnake,
            HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        String effectiveScope = firstText(scope, tab, role);
        String effectiveGroupType = firstText(groupType, groupTypeCamel);
        Long effectivePageNum = pageNum != null ? pageNum : page;
        Long effectivePageSize = pageSize != null ? pageSize : pageSizeSnake;
        return Result.success(groupService.listGroups(effectiveScope, effectiveGroupType, keyword,
                effectivePageNum, effectivePageSize, principal));
    }

    /**
     * 查询群组详情。
     *
     * <p>返回成员、授权、密钥、审批计数与当前用户权限；非成员返回 404。
     *
     * @param id      群组 ID
     * @param request HTTP 请求
     * @return 群组详情
     */
    @RequireLogin
    @GetMapping("/{id}")
    public Result<GroupDetailResponse> detail(@PathVariable("id") String id, HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(groupService.getGroup(id, principal));
    }

    /**
     * 查询群组访问密钥列表。
     *
     * <p>群主、群成员与系统管理员可查看；密钥为群组级、不绑定成员，列表只返回脱敏后的密钥值
     * （前 8 位与后 4 位），完整明文不会出现在列表中。非成员访问返回 404。
     *
     * @param id      群组 ID
     * @param request HTTP 请求
     * @return 脱敏后的访问密钥列表
     */
    @RequireLogin
    @GetMapping("/{id}/access-keys")
    public Result<List<GroupAccessKeyResponse>> accessKeys(@PathVariable("id") String id,
                                                           HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(groupService.listAccessKeys(id, principal));
    }

    /**
     * 生成群组访问密钥。
     *
     * <p>仅群主或系统管理员可调用；生成 {@code skh_u_} 前缀访问密钥并返回完整明文一次，
     * 后续列表只返回脱敏值；成功/失败均写入审计。
     *
     * @param body    创建请求
     * @param request HTTP 请求
     * @return 创建结果，包含完整密钥明文
     */
    @RequirePermission(RolePermissions.GROUP_KEY_MANAGE)
    @PostMapping("/key/create")
    public Result<GroupAccessKeyCreateResponse> createAccessKey(
            @Valid @RequestBody GroupAccessKeyCreateRequest body, HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(groupService.createAccessKey(body, principal));
    }

    /**
     * 删除群组访问密钥。
     *
     * <p>仅群主或系统管理员可调用；删除后密钥立即失效，密钥不存在时按幂等成功返回；实际删除写入审计。
     *
     * @param body    删除请求
     * @param request HTTP 请求
     * @return 删除结果
     */
    @RequirePermission(RolePermissions.GROUP_KEY_MANAGE)
    @PostMapping("/key/delete")
    public Result<GroupAccessKeyDeleteResponse> deleteAccessKey(
            @Valid @RequestBody GroupAccessKeyDeleteRequest body, HttpServletRequest request) {
        AccessPrincipal principal = AccessPrincipalHolder.require(request);
        return Result.success(groupService.deleteAccessKey(body, principal));
    }

    /**
     * 返回第一个非空字符串。
     *
     * @param values 候选值
     * @return 第一个非空值；全部为空返回 null
     */
    private String firstText(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value;
            }
        }
        return null;
    }
}
