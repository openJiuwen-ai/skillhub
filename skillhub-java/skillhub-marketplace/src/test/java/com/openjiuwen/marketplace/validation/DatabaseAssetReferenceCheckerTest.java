package com.openjiuwen.marketplace.validation;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.openjiuwen.common.data.entity.MarketAssets;
import com.openjiuwen.common.data.service.MarketAssetsService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.*;

/** 外部资产引用检查不写数据库，并能识别类型错误、不可用与歧义名称。 */
@ExtendWith(MockitoExtension.class)
class DatabaseAssetReferenceCheckerTest {
    @Mock private MarketAssetsService assets;
    @InjectMocks private DatabaseAssetReferenceChecker checker;

    @Test @DisplayName("当前发布者的引用优先于其他发布者同名公开资产")
    void prefersOwnNamespace() {
        given(assets.list(any(LambdaQueryWrapper.class))).willReturn(List.of(
                MarketAssets.builder().name("expert").assetType("agent-template").publisherId("u1").build(),
                MarketAssets.builder().name("expert").assetType("agent-template").publisherId("u2").build(),
                MarketAssets.builder().name("skill").assetType("skill").publisherId("u1").build()));
        assertThatCode(() -> checker.check("u1", List.of("expert"), List.of("skill"))).doesNotThrowAnyException();
        then(assets).should().list(any(LambdaQueryWrapper.class));
        then(assets).shouldHaveNoMoreInteractions();
    }

    @Test @DisplayName("不存在或类型不符的引用返回包校验失败")
    void rejectsMissingOrWrongType() {
        given(assets.list(any(LambdaQueryWrapper.class))).willReturn(List.of(
                MarketAssets.builder().name("expert").assetType("agent-plugin").publisherId("u1").build()));
        assertThatThrownBy(() -> checker.check("u1", List.of("expert"), List.of()))
                .isInstanceOf(PackageValidationException.class).hasMessageContaining("ASSET_REFERENCE");
    }

    @Test @DisplayName("跨发布者同名且无当前发布者版本时拒绝歧义")
    void rejectsAmbiguousPublicNames() {
        given(assets.list(any(LambdaQueryWrapper.class))).willReturn(List.of(
                MarketAssets.builder().name("expert").assetType("agent-template").publisherId("u2").build(),
                MarketAssets.builder().name("expert").assetType("agent-template").publisherId("u3").build()));
        assertThatThrownBy(() -> checker.check("u1", List.of("expert"), List.of())).isInstanceOf(PackageValidationException.class);
    }
}
