package com.openjiuwen.iam.access;

import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.security.ArtifactPrincipal;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 用户及管理员权限来自当前数据库角色，群组密钥和匿名请求不能代替登录用户。 */
class SystemPermissionServiceTest {
    private final UsersService users = mock(UsersService.class);
    private final SystemPermissionService service = new SystemPermissionService(users);
    private final ArtifactPrincipal principal = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");

    /** 下载流水复用统计查看矩阵：审核员与系统管理员可查，普通用户、停用及群组主体不可查。 */
    @Test
    void statisticsViewUsesCurrentRoleAndRejectsNonUserIdentities() {
        var user = Users.builder().userId("admin").status("active").roleCode("REVIEWER").build();
        given(users.getById("admin")).willReturn(user);
        service.require(principal, RolePermissions.STATS_VIEW);
        user.setRoleCode("SYSTEM_ADMIN"); service.require(principal, RolePermissions.STATS_VIEW);
        user.setRoleCode("USER");
        assertThatThrownBy(() -> service.require(principal, RolePermissions.STATS_VIEW))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10003));
        user.setRoleCode("REVIEWER"); user.setStatus("disabled");
        assertThatThrownBy(() -> service.require(principal, RolePermissions.STATS_VIEW))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        for (var subject : java.util.List.of(ArtifactPrincipal.anonymous(), new ArtifactPrincipal(null, "g", ConsumerType.APP, "g"))) {
            assertThatThrownBy(() -> service.require(subject, RolePermissions.STATS_VIEW))
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
    }
    /** 普通用户、审核员及管理员都可浏览公开市场，不借用发布或系统管理权限。 */
    @Test @DisplayName("三类有效登录用户均拥有市场查看权限，停用及已删除用户仍被拒绝")
    void marketViewAllowsAllActiveRolesAndRejectsInvalidUsers() {
        var user=Users.builder().userId("admin").status("active").build(); given(users.getById("admin")).willReturn(user);
        for (UserRole role : UserRole.values()) {
            user.setRoleCode(role.getCode()); service.require(principal, RolePermissions.ASSET_VIEW);
        }
        user.setStatus("disabled");
        assertThatThrownBy(() -> service.require(principal, RolePermissions.ASSET_VIEW)).isInstanceOfSatisfying(BizException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(10002));
        given(users.getById("admin")).willReturn(null);
        assertThatThrownBy(() -> service.require(principal, RolePermissions.ASSET_VIEW)).isInstanceOfSatisfying(BizException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(10002));
    }
    /** 群组消费密钥不是用户登录令牌，不能查询登录后的市场入口。 */
    @Test @DisplayName("市场查看拒绝匿名及群组密钥主体")
    void marketViewRejectsAnonymousAndGroupCredentials() {
        for (var subject : java.util.List.of(ArtifactPrincipal.anonymous(), new ArtifactPrincipal(null,"g",ConsumerType.APP,"g"))) {
            assertThatThrownBy(() -> service.require(subject, RolePermissions.ASSET_VIEW)).isInstanceOfSatisfying(BizException.class,
                    ex -> assertThat(ex.getCode()).isEqualTo(10002));
        }
        then(users).shouldHaveNoInteractions();
    }
    @Test @DisplayName("管理员可重建，角色降级和停用立即失效")
    void checksCurrentRoleEveryTime() {
        var user = Users.builder().userId("admin").status("active").roleCode("SYSTEM_ADMIN").build(); given(users.getById("admin")).willReturn(user);
        service.require(principal, RolePermissions.SYSTEM_CONFIG); user.setRoleCode("USER");
        assertThatThrownBy(() -> service.require(principal, RolePermissions.SYSTEM_CONFIG)).isInstanceOf(BizException.class);
        user.setRoleCode("SYSTEM_ADMIN"); user.setStatus("disabled");
        assertThatThrownBy(() -> service.require(principal, RolePermissions.SYSTEM_CONFIG)).isInstanceOf(BizException.class);
    }
    @Test @DisplayName("匿名或群组身份不能以管理员身份调用")
    void rejectsAnonymousAndGroup() {
        assertThatThrownBy(() -> service.require(ArtifactPrincipal.anonymous(), RolePermissions.SYSTEM_CONFIG)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.require(new ArtifactPrincipal(null, "g", ConsumerType.APP, "g"), RolePermissions.SYSTEM_CONFIG)).isInstanceOf(BizException.class);
        then(users).shouldHaveNoInteractions();
    }
}
