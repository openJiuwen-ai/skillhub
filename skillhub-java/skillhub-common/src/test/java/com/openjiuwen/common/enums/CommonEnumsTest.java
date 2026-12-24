package com.openjiuwen.common.enums;

import com.openjiuwen.common.web.StringCodeEnumConverterFactory;
import com.openjiuwen.common.web.WebMvcConfig;
import org.junit.jupiter.api.Test;
import org.springframework.format.support.DefaultFormattingConversionService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 公共枚举与请求参数转换测试。
 */
class CommonEnumsTest {

    @Test
    void shouldUseDatabaseCodesForPublicEnums() {
        assertThat(AssetType.AGENT_PLUGIN.getCode()).isEqualTo("agent-plugin");
        assertThat(StorageMode.GIT.getCode()).isEqualTo("git");
        assertThat(Lifecycle.DEPRECATED.getCode()).isEqualTo("deprecated");
        assertThat(ModerationStatus.PENDING.getCode()).isEqualTo("PENDING");
        assertThat(UserRole.SYSTEM_ADMIN.getCode()).isEqualTo("SYSTEM_ADMIN");
        assertThat(GroupType.APP.getCode()).isEqualTo("app");
        assertThat(ReviewStatus.SCANNING.getCode()).isEqualTo("scanning");
        assertThat(ScanStatus.DONE.getCode()).isEqualTo("done");
        assertThat(ConsumerType.ANONYMOUS.getCode()).isEqualTo("anonymous");
        assertThat(ViewerType.USER.getCode()).isEqualTo("user");
        assertThat(NotificationType.REVIEW.getCode()).isEqualTo("review");
        assertThat(FeedbackStatus.RESOLVED.getCode()).isEqualTo("resolved");
    }

    @Test
    void shouldLookupEnumByCode() {
        assertThat(StringCodeEnums.fromCode(AssetType.class, "agent-mcp")).isEqualTo(AssetType.AGENT_MCP);
        assertThat(StringCodeEnums.fromCodeOrNull(AssetType.class, "unknown")).isNull();
        assertThatThrownBy(() -> StringCodeEnums.fromCode(AssetType.class, "unknown"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown");
    }

    @Test
    void shouldCheckRolePermissionMatrix() {
        assertThat(RolePermissions.MODERATION_REVIEW.isGranted(UserRole.REVIEWER)).isTrue();
        assertThat(RolePermissions.MODERATION_REVIEW.isGranted(UserRole.USER)).isFalse();
        assertThat(RolePermissions.USER_MANAGE.isGranted(UserRole.SYSTEM_ADMIN)).isTrue();
        assertThat(RolePermissions.codesOf(UserRole.USER)).contains("asset.publish", "group.manage")
                .doesNotContain("user.manage", "audit.view");
        assertThat(RolePermissions.codesOf(UserRole.REVIEWER)).contains("audit.view", "stats.view");
        assertThat(RolePermissions.codesOf(UserRole.SYSTEM_ADMIN)).contains("user.manage", "review_flow.manage");
    }

    @Test
    void shouldConvertRequestParameterByCode() {
        DefaultFormattingConversionService conversionService = new DefaultFormattingConversionService();
        new WebMvcConfig().addFormatters(conversionService);

        assertThat(conversionService.convert("agent-plugin", AssetType.class)).isEqualTo(AssetType.AGENT_PLUGIN);
        assertThat(conversionService.convert("active", UserStatus.class)).isEqualTo(UserStatus.ACTIVE);
        assertThatThrownBy(() -> conversionService.convert("AGENT_PLUGIN", AssetType.class))
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldKeepConverterFactoryStandalone() {
        StringCodeEnumConverterFactory factory = new StringCodeEnumConverterFactory();
        assertThat(factory.getConverter(UserRole.class).convert("REVIEWER")).isEqualTo(UserRole.REVIEWER);
    }
}
