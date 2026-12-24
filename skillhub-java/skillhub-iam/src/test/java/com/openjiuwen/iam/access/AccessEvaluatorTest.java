package com.openjiuwen.iam.access;

import com.openjiuwen.common.enums.AssetAccessAction;
import com.openjiuwen.common.security.*;
import com.openjiuwen.common.data.entity.MarketAssetVersions;
import com.openjiuwen.common.data.query.AssetVersionScope;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.BDDMockito.*;

/** 旧下载契约只转调公共服务；原有权限场景已迁移到 AssetAccessServiceTest 执行真实规则。 */
class AccessEvaluatorTest {
    @Test
    @DisplayName("旧下载接口委托统一DOWNLOAD动作并返回本次目标版本")
    void delegatesToSharedEvaluator() {
        var shared = mock(AssetAccessEvaluator.class);
        var principal = ArtifactPrincipal.anonymous();
        var target = MarketAssetVersions.builder().versionId("requested").assetId("a").build();
        var effective = MarketAssetVersions.builder().versionId("latest").assetId("a").build();
        given(shared.decide(principal, AssetAccessAction.DOWNLOAD, "a", "requested"))
                .willReturn(new AssetAccessDecision("a", target, effective,
                        new AssetVersionScope("a", true, Set.of()), Set.of(AssetAccessAction.DOWNLOAD)));
        assertThat(new AccessEvaluator(shared).decide(principal, "a", "requested")).isSameAs(target);
        then(shared).should().decide(principal, AssetAccessAction.DOWNLOAD, "a", "requested");
        then(shared).shouldHaveNoMoreInteractions();
    }
}
