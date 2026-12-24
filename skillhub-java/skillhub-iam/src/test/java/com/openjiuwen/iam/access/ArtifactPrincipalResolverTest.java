package com.openjiuwen.iam.access;

import com.openjiuwen.iam.entity.MarketGroupAccessKeys;
import com.openjiuwen.iam.entity.MarketGroups;
import com.openjiuwen.iam.entity.UserTokens;
import com.openjiuwen.iam.service.MarketGroupAccessKeysService;
import com.openjiuwen.iam.service.MarketGroupsService;
import com.openjiuwen.iam.service.UserTokensService;

import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.service.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import com.openjiuwen.common.constant.TimeConstants;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.*;

/** Token 空闲过期、停用用户和群组密钥生命周期测试。 */
@ExtendWith(MockitoExtension.class)
class ArtifactPrincipalResolverTest {
    @Mock private UserTokensService tokens;
    @Mock private UsersService users;
    @Mock private MarketGroupAccessKeysService keys;
    @Mock private MarketGroupsService groups;
    @InjectMocks private ArtifactPrincipalResolverImpl resolver;

    /** 纯单测中初始化更新 Wrapper 所需的实体字段缓存。 */
    @BeforeEach
    void initializeMapping() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        TableInfoHelper.initTableInfo(assistant, MarketGroupAccessKeys.class);
        TableInfoHelper.initTableInfo(assistant, UserTokens.class);
    }

    @Test
    @DisplayName("无凭据允许匿名，错误凭据不得降级匿名")
    void invalidCredentialsDoNotBecomeAnonymous() {
        assertThat(resolver.resolve(null).consumerType()).isEqualTo(ConsumerType.ANONYMOUS);
        assertThatThrownBy(() -> resolver.resolve("Basic foo")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> resolver.resolve("Bearer ")).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("超过七天空闲令牌被拒绝")
    void expiresIdleToken() {
        given(tokens.getOne(any())).willReturn(UserTokens.builder().userId("u")
                .lastActiveAt(LocalDateTime.now(TimeConstants.ZONE).minusDays(8)).build());
        assertThatThrownBy(() -> resolver.resolve("Bearer token"))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        then(users).shouldHaveNoInteractions();
    }

    @Test
    @DisplayName("停用用户即使令牌存在也不可下载")
    void disabledUserIsRejected() {
        given(tokens.getOne(any())).willReturn(UserTokens.builder().userId("u")
                .lastActiveAt(LocalDateTime.now(TimeConstants.ZONE)).build());
        given(users.getById("u")).willReturn(Users.builder().userId("u").status("disabled").build());
        assertThatThrownBy(() -> resolver.resolve("Bearer token")).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("有效群组密钥按群组身份访问，不绑定创建人成员关系")
    void keyUsesGroupIdentity() {
        given(keys.getOne(any())).willReturn(MarketGroupAccessKeys.builder().accessKeyId("k").groupId("g").createdBy("owner").build());
        given(groups.getById("g")).willReturn(MarketGroups.builder().groupId("g").groupType("app").build());
        var principal = resolver.resolve("Bearer skh_u_" + "a".repeat(43));
        assertThat(principal.groupId()).isEqualTo("g");
        assertThat(principal.userId()).isNull();
        assertThat(principal.consumerType()).isEqualTo(ConsumerType.APP);
        assertThat(principal.consumerId()).isEqualTo("owner");
    }

    @Test
    @DisplayName("群组已删除时密钥立即失效")
    void deletedGroupInvalidatesKey() {
        given(keys.getOne(any())).willReturn(MarketGroupAccessKeys.builder().accessKeyId("k").groupId("g").build());
        assertThatThrownBy(() -> resolver.resolve("Bearer skh_u_" + "a".repeat(43)))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10013));
    }
}
