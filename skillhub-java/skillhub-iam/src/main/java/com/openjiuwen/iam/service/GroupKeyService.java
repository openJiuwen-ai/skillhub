package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.openjiuwen.iam.dto.GroupKeyAuthResponse;
import com.openjiuwen.iam.dto.GroupKeyGrantScopeResponse;
import com.openjiuwen.iam.entity.MarketGroupAccessKeys;
import com.openjiuwen.iam.entity.MarketGroupSkillGrants;
import com.openjiuwen.iam.entity.MarketGroups;
import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.AccessAction;
import com.openjiuwen.common.security.AccessDecision;
import com.openjiuwen.common.security.AccessEvaluator;
import com.openjiuwen.common.security.AccessPrincipal;
import com.openjiuwen.common.security.AccessResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 群组访问密钥鉴权与授权范围解析服务。
 *
 * <p>按 {@code key_value} 点查密钥并校验所属群组存在，解析为
 * {@link AccessPrincipal#groupKey(String)} 主体供 {@link AccessEvaluator} 使用；
 * 密钥删除或群组删除后查不到记录，直接返回 401。鉴权成功时异步刷新密钥的
 * {@code last_used_at}。授权范围只包含本群组授权且当前仍可访问的资产/版本。
 */
@Service
public class GroupKeyService {

    /** 群组访问密钥前缀 */
    public static final String GROUP_KEY_PREFIX = "skh_u_";

    /** 密钥值最大长度（与 market_group_access_keys.key_value 列长度一致） */
    private static final int KEY_VALUE_MAX_LENGTH = 128;

    private final MarketGroupAccessKeysService marketGroupAccessKeysService;

    private final MarketGroupsService marketGroupsService;

    private final MarketGroupSkillGrantsService marketGroupSkillGrantsService;

    private final AccessEvaluator accessEvaluator;

    private final GroupKeyActivityService groupKeyActivityService;

    /**
     * 构造群组访问密钥鉴权服务。
     *
     * @param marketGroupAccessKeysService   群组访问密钥表级服务
     * @param marketGroupsService            群组表级服务
     * @param marketGroupSkillGrantsService  群组授权表级服务
     * @param accessEvaluator                资源访问判定引擎
     * @param groupKeyActivityService        密钥最近使用时间异步刷新服务
     */
    public GroupKeyService(MarketGroupAccessKeysService marketGroupAccessKeysService,
                           MarketGroupsService marketGroupsService,
                           MarketGroupSkillGrantsService marketGroupSkillGrantsService,
                           AccessEvaluator accessEvaluator,
                           GroupKeyActivityService groupKeyActivityService) {
        this.marketGroupAccessKeysService = marketGroupAccessKeysService;
        this.marketGroupsService = marketGroupsService;
        this.marketGroupSkillGrantsService = marketGroupSkillGrantsService;
        this.accessEvaluator = accessEvaluator;
        this.groupKeyActivityService = groupKeyActivityService;
    }

    /**
     * 判断凭据是否具有群组访问密钥前缀。
     *
     * @param credential 请求中的凭据
     * @return 为空或非群组密钥前缀返回 false
     */
    public static boolean isGroupKeyCredential(String credential) {
        return StringUtils.hasText(credential) && credential.trim().startsWith(GROUP_KEY_PREFIX);
    }

    /**
     * 鉴权群组访问密钥。
     *
     * <p>按 {@code key_value} 点查密钥，密钥不存在、格式不合法、所属群组不存在均返回
     * {@code 401 / 10021}；成功后异步刷新 {@code last_used_at}，返回只带群组上下文的访问主体。
     * 这里按 Java 字符串精确比较密钥值，避免数据库大小写不敏感排序规则造成误匹配。
     *
     * @param credential 群组访问密钥明文
     * @return 群组访问密钥访问主体
     */
    public AccessPrincipal authenticate(String credential) {
        if (!isGroupKeyCredential(credential)) {
            throw new BizException(CommonErrorCode.GROUP_KEY_INVALID);
        }
        String keyValue = credential.trim();
        if (keyValue.length() > KEY_VALUE_MAX_LENGTH || !isBase62Suffix(keyValue)) {
            throw new BizException(CommonErrorCode.GROUP_KEY_INVALID);
        }

        MarketGroupAccessKeys key = marketGroupAccessKeysService.getOne(
                new LambdaQueryWrapper<MarketGroupAccessKeys>()
                        .eq(MarketGroupAccessKeys::getKeyValue, keyValue));
        // MySQL 默认排序规则不区分大小写，必须再做一次精确比较，防止篡改大小写后仍通过鉴权
        if (key == null || !keyValue.equals(key.getKeyValue())
                || !StringUtils.hasText(key.getGroupId())) {
            throw new BizException(CommonErrorCode.GROUP_KEY_INVALID);
        }
        MarketGroups group = marketGroupsService.getById(key.getGroupId());
        if (group == null) {
            throw new BizException(CommonErrorCode.GROUP_KEY_INVALID);
        }
        groupKeyActivityService.refreshLastUsed(key.getAccessKeyId(),
                LocalDateTime.now(TimeConstants.ZONE));
        return AccessPrincipal.groupKey(group.getGroupId());
    }

    /**
     * 校验密钥前缀之后的随机部分是否只包含 Base62 字符。
     *
     * @param keyValue 已去除首尾空白的密钥值
     * @return 前缀之后至少一位且全部为字母/数字返回 true
     */
    private boolean isBase62Suffix(String keyValue) {
        int prefixLength = GROUP_KEY_PREFIX.length();
        if (keyValue.length() <= prefixLength) {
            return false;
        }
        for (int i = prefixLength; i < keyValue.length(); i++) {
            char value = keyValue.charAt(i);
            boolean digit = value >= '0' && value <= '9';
            boolean upper = value >= 'A' && value <= 'Z';
            boolean lower = value >= 'a' && value <= 'z';
            if (!digit && !upper && !lower) {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析当前群组访问密钥的授权范围。
     *
     * <p>仅群组密钥主体可调用；只返回本群组授权、且经 {@link AccessEvaluator} 判定当前可访问的
     * 资产/版本。未指定版本的授权项以 {@code versionId=null} 表示该资产全部已过审可用版本。
     *
     * @param principal 当前访问主体
     * @return 群组与授权范围
     */
    public GroupKeyAuthResponse resolveAuthorizedScope(AccessPrincipal principal) {
        if (principal == null || !principal.isGroupKey()
                || !StringUtils.hasText(principal.getGroupKeyGroupId())) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "仅支持群组访问密钥查询授权范围");
        }
        String groupId = principal.getGroupKeyGroupId();
        MarketGroups group = marketGroupsService.getById(groupId);
        if (group == null) {
            throw new BizException(CommonErrorCode.GROUP_KEY_INVALID);
        }
        List<MarketGroupSkillGrants> grants = marketGroupSkillGrantsService.list(
                new LambdaQueryWrapper<MarketGroupSkillGrants>()
                        .eq(MarketGroupSkillGrants::getGroupId, groupId)
                        .orderByAsc(MarketGroupSkillGrants::getAssetId)
                        .orderByAsc(MarketGroupSkillGrants::getVersionId));
        List<GroupKeyGrantScopeResponse> scopes = new ArrayList<>();
        if (grants != null) {
            for (MarketGroupSkillGrants grant : grants) {
                if (!StringUtils.hasText(grant.getAssetId())) {
                    continue;
                }
                // 使用统一访问判定引擎过滤未过审/下架/不存在等当前不可访问的授权项
                AccessDecision decision = accessEvaluator.decide(principal, AccessAction.VIEW,
                        AccessResource.asset(grant.getAssetId(), grant.getVersionId()));
                if (decision.isAllowed()) {
                    scopes.add(GroupKeyGrantScopeResponse.builder()
                            .assetId(grant.getAssetId())
                            .versionId(grant.getVersionId())
                            .build());
                }
            }
        }
        return GroupKeyAuthResponse.builder()
                .authenticated(true)
                .groupId(groupId)
                .groupName(group.getName())
                .grants(scopes)
                .build();
    }
}
