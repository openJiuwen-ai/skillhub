package com.openjiuwen.iam.access;

import com.openjiuwen.iam.entity.MarketGroupMembers;
import com.openjiuwen.iam.entity.MarketGroupSkillGrants;
import com.openjiuwen.iam.entity.MarketGroups;
import com.openjiuwen.iam.service.MarketGroupMembersService;
import com.openjiuwen.iam.service.MarketGroupSkillGrantsService;
import com.openjiuwen.iam.service.MarketGroupsService;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.data.entity.*;
import com.openjiuwen.common.data.service.*;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.*;

/** 匿名、作者、管理员与群组的统一读取判定回归，不访问真实数据库或对象存储。 */
@ExtendWith(MockitoExtension.class)
class AssetAccessServiceTest {
    @Mock private MarketAssetsService assets;
    @Mock private MarketAssetVersionsService versions;
    @Mock private MarketGroupMembersService members;
    @Mock private MarketGroupsService groups;
    @Mock private MarketGroupSkillGrantsService grants;
    @Mock private UsersService users;
    @InjectMocks private AssetAccessService evaluator;

    /** 为 Lambda 查询初始化真实字段映射。 */
    @BeforeEach
    void initializeMapping() {
        for (Class<?> type : List.of(MarketGroupMembers.class, MarketGroups.class, MarketGroupSkillGrants.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), type);
        }
    }

    /** 提供一个发布成功的资产，资产列表桩刻意不依赖调用方传入顺序。 */
    private MarketAssets asset(String id, String visibility, String lifecycle) {
        return MarketAssets.builder().assetId(id).publisherId("owner").visibility(visibility).lifecycle(lifecycle).build();
    }

    /** 构造真实值对象而非模拟实体。 */
    private MarketAssetVersions version(String id, String assetId) {
        return MarketAssetVersions.builder().versionId(id).assetId(assetId).version("1.0.0")
                .moderationStatus("APPROVED").publishResult("success").build();
    }

    /** 角色只通过数据库桩提供，公共调用入参不携带角色。 */
    private ArtifactPrincipal user(String id, String role) {
        given(users.getById(id)).willReturn(Users.builder().userId(id).status("active").roleCode(role).build());
        return new ArtifactPrincipal(id, null, ConsumerType.USER, id);
    }

    /** 群组密钥的 consumerId 即使与资产作者一致也不产生作者权限。 */
    private ArtifactPrincipal groupKey() {
        given(groups.getById("g")).willReturn(MarketGroups.builder().groupId("g").build());
        return new ArtifactPrincipal(null, "g", ConsumerType.APP, "owner");
    }

    /** 授权行同时携带资产和群组，防止测试桩无条件放宽范围。 */
    private MarketGroupSkillGrants grant(String versionId) {
        return MarketGroupSkillGrants.builder().groupId("g").assetId("a").versionId(versionId).build();
    }

    /** 统一断言公共业务码。 */
    private void rejects(Runnable invocation, int code) {
        assertThatThrownBy(invocation::run).isInstanceOfSatisfying(BizException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(code));
    }

    @ParameterizedTest @ValueSource(strings = {"VIEW", "LIST_FILES", "PREVIEW", "DOWNLOAD"})
    @DisplayName("匿名可读取公开已发布资产的有效版本，无用户表或群组查询")
    void anonymousPublicRead(String code) {
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "public", "published")));
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(version("v", "a")));
        var result = evaluator.decide(ArtifactPrincipal.anonymous(), AssetAccessAction.fromCode(code), "a", null);
        assertThat(result.targetVersion().getVersionId()).isEqualTo("v");
        assertThat(result.effectiveVersion().getVersionId()).isEqualTo("v");
        assertThat(result.canDownload()).isTrue();
        assertThat(result.versionScope().allVersions()).isTrue();
        assertThat(result.canViewAllVersions()).isFalse();
        assertThat(result.allowedActions()).doesNotContain(AssetAccessAction.PLAYGROUND);
        then(users).shouldHaveNoInteractions();
        then(grants).shouldHaveNoInteractions();
    }

    @ParameterizedTest @ValueSource(strings = {"draft", "published", "offline", "deprecated"})
    @DisplayName("匿名私有资源统一404，不能探测生命周期")
    void privateLifecycleDoesNotLeak(String lifecycle) {
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", lifecycle)));
        rejects(() -> evaluator.decide(ArtifactPrincipal.anonymous(), AssetAccessAction.DOWNLOAD, "a", null), 10004);
        then(versions).shouldHaveNoInteractions();
    }

    @ParameterizedTest @ValueSource(strings = {"offline", "deprecated"})
    @DisplayName("公开资产下架或废弃的下载返回410")
    void blocksOfflineAsset(String lifecycle) {
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "public", lifecycle)));
        rejects(() -> evaluator.decide(ArtifactPrincipal.anonymous(), AssetAccessAction.DOWNLOAD, "a", null), 10012);
        then(versions).shouldHaveNoInteractions();
    }

    @Test @DisplayName("指定下架版本返回410，不自动替换版本")
    void explicitOfflineDoesNotFallback() {
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "public", "published")));
        var target = version("v", "a");
        target.setPublishResult("offline");
        given(versions.getById("v")).willReturn(target);
        rejects(() -> evaluator.decide(ArtifactPrincipal.anonymous(), AssetAccessAction.DOWNLOAD, "a", "v"), 10012);
        then(versions).should(never()).findLatestAvailable(anyList());
    }

    @Test @DisplayName("版本归属不匹配先返回404，不泄露另一个资产的下架状态")
    void rejectsCrossAssetVersion() {
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "public", "published")));
        var target = version("v", "another");
        target.setPublishResult("offline");
        given(versions.getById("v")).willReturn(target);
        rejects(() -> evaluator.decide(ArtifactPrincipal.anonymous(), AssetAccessAction.DOWNLOAD, "a", "v"), 10004);
    }

    @Test @DisplayName("作者查看指定待审版本时对外有效版本仍指向旧已过审版本")
    void pendingTargetDoesNotBecomeEffective() {
        var principal = user("owner", "USER");
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "published")));
        var pending = version("pending", "a");
        pending.setModerationStatus("PENDING");
        pending.setPublishResult("pending");
        given(versions.getById("pending")).willReturn(pending);
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(version("old", "a")));
        var result = evaluator.decide(principal, AssetAccessAction.VIEW, "a", "pending");
        assertThat(result.targetVersion().getVersionId()).isEqualTo("pending");
        assertThat(result.effectiveVersion().getVersionId()).isEqualTo("old");
        assertThat(result.canDownload()).isFalse();
        rejects(() -> evaluator.decide(principal, AssetAccessAction.DOWNLOAD, "a", "pending"), 10004);
    }

    @ParameterizedTest @ValueSource(strings = {"draft", "offline", "deprecated"})
    @DisplayName("作者可查看非上架资产，但不会得到对外版本或下载许可")
    void ownerManagementView(String lifecycle) {
        var principal = user("owner", "USER");
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", lifecycle)));
        given(versions.findLatestForManagement(List.of("a"))).willReturn(List.of(version("v", "a")));
        var result = evaluator.decide(principal, AssetAccessAction.VIEW, "a", null);
        assertThat(result.effectiveVersion()).isNull();
        assertThat(result.canDownload()).isFalse();
        assertThat(result.canViewAllVersions()).isTrue();
        then(versions).should(never()).findLatestAvailable(anyList());
    }

    @Test @DisplayName("数据库管理员可查看草稿，普通审核员不会因此获得私有资产查看权")
    void adminRoleIsReadFromDatabase() {
        var principal = user("admin", "SYSTEM_ADMIN");
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "draft")));
        given(versions.findLatestForManagement(List.of("a"))).willReturn(List.of(version("draft", "a")));
        var adminDecision = evaluator.decide(principal, AssetAccessAction.VIEW, "a", null);
        assertThat(adminDecision.canDownload()).isFalse();
        assertThat(adminDecision.canViewAllVersions()).isTrue();
        var reviewer = user("reviewer", "REVIEWER");
        rejects(() -> evaluator.decide(reviewer, AssetAccessAction.VIEW, "a", null), 10004);
    }

    @Test @DisplayName("管理员查看他人私有已发布资产不会自动扩大下载授权")
    void managementReadDoesNotGrantDownload() {
        var principal = user("admin", "SYSTEM_ADMIN");
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "published")));
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(version("v", "a")));
        var view = evaluator.decide(principal, AssetAccessAction.VIEW, "a", null);
        assertThat(view.effectiveVersion().getVersionId()).isEqualTo("v");
        assertThat(view.canDownload()).isFalse();
        rejects(() -> evaluator.decide(principal, AssetAccessAction.DOWNLOAD, "a", null), 10004);
    }

    @Test @DisplayName("群组密钥访问公开资产也只允许授权版本，不能借创建者身份绕过")
    void keyCannotEscapeScope() {
        var principal = groupKey();
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "public", "published")));
        given(grants.list(any(LambdaQueryWrapper.class))).willReturn(List.of(grant("allowed")));
        var other = version("other", "a");
        other.setPublishResult("offline");
        given(versions.getById("other")).willReturn(other);
        rejects(() -> evaluator.decide(principal, AssetAccessAction.DOWNLOAD, "a", "other"), 10004);
        then(users).shouldHaveNoInteractions();
    }

    @Test @DisplayName("NULL授权覆盖全部有效版本，多条指定授权合并为版本集合")
    void mergesAllAndSpecificGrants() {
        var principal = groupKey();
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "published")));
        given(grants.list(any(LambdaQueryWrapper.class))).willReturn(List.of(grant("v1"), grant("v2")), List.of(grant(null)));
        given(versions.findLatestAvailable(anyList())).willAnswer(call -> {
            List<com.openjiuwen.common.data.query.AssetVersionScope> scopes = call.getArgument(0);
            var scope = scopes.get(0);
            if (!scope.allVersions()) assertThat(scope.versionIds()).containsExactlyInAnyOrder("v1", "v2");
            return List.of(version(scope.allVersions() ? "v3" : "v2", "a"));
        });
        assertThat(evaluator.decide(principal, AssetAccessAction.DOWNLOAD, "a", null).targetVersion().getVersionId()).isEqualTo("v2");
        assertThat(evaluator.decide(principal, AssetAccessAction.DOWNLOAD, "a", null).targetVersion().getVersionId()).isEqualTo("v3");
    }

    @Test @DisplayName("组成员按仍存在的群组授权获得私有资产访问权")
    void memberUsesExistingGroups() {
        var principal = user("member", "USER");
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "published")));
        given(members.list(any(LambdaQueryWrapper.class))).willReturn(List.of(MarketGroupMembers.builder().groupId("g").userId("member").build()));
        given(groups.listByIds(anyCollection())).willReturn(List.of(MarketGroups.builder().groupId("g").build()));
        given(grants.list(any(LambdaQueryWrapper.class))).willReturn(List.of(grant("v")));
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(version("v", "a")));
        assertThat(evaluator.decide(principal, AssetAccessAction.DOWNLOAD, "a", null).targetVersion().getVersionId()).isEqualTo("v");
    }

    @Test @DisplayName("群主即使没有成员行也可按自己群组的授权读取")
    void ownerOfGroupUsesGroupGrants() {
        var principal = user("group-owner", "USER");
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "published")));
        given(groups.list(any(LambdaQueryWrapper.class))).willReturn(List.of(MarketGroups.builder().groupId("g").ownerId("group-owner").build()));
        given(groups.listByIds(anyCollection())).willReturn(List.of(MarketGroups.builder().groupId("g").build()));
        given(grants.list(any(LambdaQueryWrapper.class))).willReturn(List.of(grant("v")));
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(version("v", "a")));
        var result = evaluator.decide(principal, AssetAccessAction.VIEW, "a", null);
        assertThat(result.versionScope().allVersions()).isFalse();
        assertThat(result.versionScope().versionIds()).containsExactly("v");
    }

    @Test @DisplayName("残留成员行不能使已删除群组的授权继续生效")
    void deletedGroupDoesNotGrantAccess() {
        var principal = user("member", "USER");
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "published")));
        given(members.list(any(LambdaQueryWrapper.class))).willReturn(List.of(MarketGroupMembers.builder().groupId("deleted").build()));
        rejects(() -> evaluator.decide(principal, AssetAccessAction.VIEW, "a", null), 10004);
        then(grants).shouldHaveNoInteractions();
    }

    @Test @DisplayName("撤销授权后下次请求立即不可见，不复用之前成功结果")
    void revokedGrantTakesEffect() {
        var principal = groupKey();
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "published")));
        given(grants.list(any(LambdaQueryWrapper.class))).willReturn(List.of(grant("v")), List.of());
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(version("v", "a")));
        assertThat(evaluator.decide(principal, AssetAccessAction.DOWNLOAD, "a", null).canDownload()).isTrue();
        rejects(() -> evaluator.decide(principal, AssetAccessAction.DOWNLOAD, "a", null), 10004);
        then(versions).should(times(1)).findLatestAvailable(anyList());
    }

    @Test @DisplayName("批量返回保持候选顺序、去重和过滤，并且只执行一次版本查询")
    void batchPreservesOrderWithoutNPlusOne() {
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "public", "published"),
                asset("hidden", "private", "published"), asset("b", "public", "published")));
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(version("va", "a"), version("vb", "b")));
        var result = evaluator.decideBatch(ArtifactPrincipal.anonymous(), AssetAccessAction.VIEW,
                List.of("b", "hidden", "a", "b", "missing"));
        assertThat(result.keySet()).containsExactly("b", "a");
        then(assets).should(times(1)).listByIds(anyCollection());
        then(versions).should(times(1)).findLatestAvailable(anyList());
        then(versions).should(never()).getById(any());
        then(users).shouldHaveNoInteractions();
    }

    @Test @DisplayName("同一主体的单条与批量结果一致，包括没有有效版本时的作者管理查看")
    void singleAndBatchAreConsistent() {
        var principal = user("owner", "USER");
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "public", "published"), asset("b", "private", "draft")));
        var publicVersion = version("va", "a");
        var draftVersion = version("vb", "b");
        draftVersion.setModerationStatus("DRAFT");
        draftVersion.setPublishResult("pending");
        given(versions.findLatestAvailable(anyList())).willReturn(List.of(publicVersion));
        given(versions.findLatestForManagement(List.of("b"))).willReturn(List.of(draftVersion));
        var batch = evaluator.decideBatch(principal, AssetAccessAction.VIEW, List.of("a", "b"));
        for (String id : List.of("a", "b")) {
            var single = evaluator.decide(principal, AssetAccessAction.VIEW, id, null);
            assertThat(single.targetVersion().getVersionId()).isEqualTo(batch.get(id).targetVersion().getVersionId());
            assertThat(single.effectiveVersion()).isEqualTo(batch.get(id).effectiveVersion());
            assertThat(single.allowedActions()).isEqualTo(batch.get(id).allowedActions());
        }
        assertThat(batch.get("b").effectiveVersion()).isNull();
        assertThat(batch.get("b").canDownload()).isFalse();
    }

    @Test @DisplayName("管理员角色撤销后下一请求不能继续读取别人的私有草稿")
    void revokedRoleTakesEffect() {
        var principal = new ArtifactPrincipal("admin", null, ConsumerType.USER, "admin");
        given(users.getById("admin")).willReturn(
                Users.builder().userId("admin").status("active").roleCode("SYSTEM_ADMIN").build(),
                Users.builder().userId("admin").status("active").roleCode("USER").build());
        given(assets.listByIds(anyCollection())).willReturn(List.of(asset("a", "private", "draft")));
        given(versions.findLatestForManagement(List.of("a"))).willReturn(List.of(version("v", "a")));
        assertThat(evaluator.decide(principal, AssetAccessAction.VIEW, "a", null).canDownload()).isFalse();
        rejects(() -> evaluator.decide(principal, AssetAccessAction.VIEW, "a", null), 10004);
        then(versions).should(times(1)).findLatestForManagement(anyCollection());
    }

    @Test @DisplayName("空批次和本期禁用在线体验不访问数据库")
    void emptyAndPlaygroundDoNotQuery() {
        assertThat(evaluator.decideBatch(ArtifactPrincipal.anonymous(), AssetAccessAction.VIEW, List.of())).isEmpty();
        rejects(() -> evaluator.decide(ArtifactPrincipal.anonymous(), AssetAccessAction.PLAYGROUND, "a", null), 10003);
        then(assets).shouldHaveNoInteractions();
        then(versions).shouldHaveNoInteractions();
    }

    @Test @DisplayName("批量超过上限和非法标识在读库前返回参数错误")
    void boundsBatchInputs() {
        rejects(() -> evaluator.decideBatch(ArtifactPrincipal.anonymous(), AssetAccessAction.VIEW, Collections.nCopies(101, "a")), 10001);
        rejects(() -> evaluator.decide(ArtifactPrincipal.anonymous(), AssetAccessAction.VIEW, "", null), 10001);
        then(assets).shouldHaveNoInteractions();
    }

    @Test @DisplayName("用户停用或角色编码不合法后，不能沿用先前身份获得权限")
    void rejectsDisabledIdentity() {
        given(users.getById("owner")).willReturn(Users.builder().userId("owner").status("disabled").roleCode("SYSTEM_ADMIN").build());
        var principal = new ArtifactPrincipal("owner", null, ConsumerType.USER, "owner");
        rejects(() -> evaluator.decide(principal, AssetAccessAction.VIEW, "a", null), 10002);
        given(users.getById("owner")).willReturn(Users.builder().userId("owner").status("active").roleCode("INVALID").build());
        rejects(() -> evaluator.decide(principal, AssetAccessAction.VIEW, "a", null), 10002);
        then(assets).shouldHaveNoInteractions();
    }
}
