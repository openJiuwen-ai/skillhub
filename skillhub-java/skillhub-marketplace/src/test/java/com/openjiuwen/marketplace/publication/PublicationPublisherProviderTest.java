package com.openjiuwen.marketplace.publication;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.enums.ConsumerType;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 发布与草稿均只采用可信登录主体及统一权限，不产生默认账号或测试身份。 */
class PublicationPublisherProviderTest {
    private final SystemPermissionEvaluator permissions = mock(SystemPermissionEvaluator.class);
    private final PublicationPublisherProvider provider = new PublicationPublisherProvider(permissions);

    /** 缺少可信身份明确返回401，不能借用其他请求身份或默认测试账号。 */
    @Test void absentIdentityFailsBeforeAnyPublisherCanBeInvented() {
        assertThatThrownBy(() -> provider.publisherId(null))
                .isInstanceOfSatisfying(BizException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(10002);
                });
    }

    @Test void beanStartsWithoutTestIdentityPropertiesOrUserTableAccess() {
        new ApplicationContextRunner().withBean(SystemPermissionEvaluator.class, () -> permissions)
                .withBean(PublicationPublisherProvider.class).run(context -> {
            assertThat(context).hasSingleBean(PublicationPublisherProvider.class);
            assertThat(context).doesNotHaveBean(com.openjiuwen.common.data.service.UsersService.class);
            var principal = new ArtifactPrincipal("real-user", null, ConsumerType.USER, "real-user");
            assertThat(context.getBean(PublicationPublisherProvider.class).publisherId(principal)).isEqualTo("real-user");
        });
    }

    /** 发布者ID来自传入的可信用户，不接受固定测试用户或包内作者替代。 */
    @Test void returnsAuthenticatedUserOnlyAfterPublishPermissionCheck() {
        var principal = new ArtifactPrincipal("real-user", null, ConsumerType.USER, "real-user");
        assertThat(provider.publisherId(principal)).isEqualTo("real-user");
        then(permissions).should().require(principal, RolePermissions.ASSET_PUBLISH);
    }

    /** 缺少身份401、群组消费身份403，均不调用发布权限或创建用户。 */
    @Test void anonymousAndGroupAreNotPublishers() {
        for (ArtifactPrincipal principal : java.util.Arrays.asList(null, ArtifactPrincipal.anonymous())) {
            assertThatThrownBy(() -> provider.publisherId(principal)).isInstanceOfSatisfying(BizException.class,
                    error -> assertThat(error.getCode()).isEqualTo(10002));
        }
        assertThatThrownBy(() -> provider.publisherId(new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner")))
                .isInstanceOfSatisfying(BizException.class, error -> assertThat(error.getCode()).isEqualTo(10003));
        then(permissions).shouldHaveNoInteractions();
    }

    /** 账号停用或权限不足时按统一权限服务的结果拒绝，不提供发布者兜底值。 */
    @Test void deniedIdentityCannotObtainPublisherId() {
        var principal = new ArtifactPrincipal("real-user", null, ConsumerType.USER, "real-user");
        for (var error : java.util.List.of(CommonErrorCode.UNAUTHORIZED, CommonErrorCode.FORBIDDEN)) {
            willThrow(new BizException(error)).given(permissions).require(principal, RolePermissions.ASSET_PUBLISH);
            assertThatThrownBy(() -> provider.publisherId(principal)).isInstanceOfSatisfying(BizException.class,
                    failure -> assertThat(failure.getCode()).isEqualTo(error.getCode()));
        }
    }
}
