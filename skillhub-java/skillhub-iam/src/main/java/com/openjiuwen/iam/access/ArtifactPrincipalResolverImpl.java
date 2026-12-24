package com.openjiuwen.iam.access;

import com.openjiuwen.iam.entity.MarketGroupAccessKeys;
import com.openjiuwen.iam.entity.UserTokens;
import com.openjiuwen.iam.service.MarketGroupAccessKeysService;
import com.openjiuwen.iam.service.MarketGroupsService;
import com.openjiuwen.iam.service.UserTokensService;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.openjiuwen.common.constant.HeaderConstants;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.enums.UserStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.ArtifactPrincipalResolver;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import com.openjiuwen.common.constant.TimeConstants;

/** 制品访问身份适配。每次回表验证，保证停用、登出和删除群组密钥立即生效。 */
@Service
@RequiredArgsConstructor
public class ArtifactPrincipalResolverImpl implements ArtifactPrincipalResolver {
    private final UserTokensService tokens;
    private final UsersService users;
    private final MarketGroupAccessKeysService keys;
    private final MarketGroupsService groups;

    /** {@inheritDoc} */
    @Override
    public ArtifactPrincipal resolve(String authorization) {
        if (authorization == null) {
            return ArtifactPrincipal.anonymous();
        }
        if (!authorization.startsWith(HeaderConstants.BEARER_PREFIX)) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        String credential = authorization.substring(HeaderConstants.BEARER_PREFIX.length());
        if (credential.isBlank() || credential.length() > 512 || credential.chars().anyMatch(Character::isWhitespace)) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        return credential.startsWith("skh_u_") ? groupKey(credential, now) : userToken(credential, now);
    }

    /** 校验用户状态及七天空闲过期，每五分钟以条件更新刷新活跃时间。 */
    private ArtifactPrincipal userToken(String credential, LocalDateTime now) {
        var token = tokens.getOne(Wrappers.<UserTokens>lambdaQuery().eq(UserTokens::getToken, credential));
        if (token == null || token.getLastActiveAt() == null || !token.getLastActiveAt().isAfter(now.minusDays(7))) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        var user = users.getById(token.getUserId());
        if (user == null || !UserStatus.ACTIVE.getCode().equals(user.getStatus())) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        if (token.getLastActiveAt().isBefore(now.minusMinutes(5))) {
            tokens.update(Wrappers.<UserTokens>lambdaUpdate().eq(UserTokens::getTokenId, token.getTokenId())
                    .lt(UserTokens::getLastActiveAt, now.minusMinutes(5)).set(UserTokens::getLastActiveAt, now));
        }
        return new ArtifactPrincipal(user.getUserId(), null, ConsumerType.USER, user.getUserId());
    }

    /** 群组密钥只绑定群组，无成员绑定和额外过期规则。 */
    private ArtifactPrincipal groupKey(String credential, LocalDateTime now) {
        if (!credential.matches("skh_u_[A-Za-z0-9]{43}")) {
            throw new BizException(CommonErrorCode.KEY_INVALID);
        }
        var key = keys.getOne(Wrappers.<MarketGroupAccessKeys>lambdaQuery().eq(MarketGroupAccessKeys::getKeyValue, credential));
        var group = key == null ? null : groups.getById(key.getGroupId());
        if (group == null) {
            throw new BizException(CommonErrorCode.KEY_INVALID);
        }
        keys.update(Wrappers.<MarketGroupAccessKeys>lambdaUpdate().eq(MarketGroupAccessKeys::getAccessKeyId, key.getAccessKeyId())
                .set(MarketGroupAccessKeys::getLastUsedAt, now));
        ConsumerType type = ConsumerType.fromCode(group.getGroupType());
        return new ArtifactPrincipal(null, group.getGroupId(), type, key.getCreatedBy());
    }
}
