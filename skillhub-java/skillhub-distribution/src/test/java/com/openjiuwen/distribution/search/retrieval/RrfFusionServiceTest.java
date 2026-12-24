package com.openjiuwen.distribution.search.retrieval;

import com.openjiuwen.distribution.search.model.RecallHit;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 文档公式与缺路、重复、权重边界的纯计算验证。 */
class RrfFusionServiceTest {
    private final RrfFusionService fusion = new RrfFusionService();
    @Test @DisplayName("默认公式使用1起始排名，不比较异构原始分数")
    void followsDocumentFormula() {
        var hits = fusion.fuse(List.of(new RecallHit("a", .9), new RecallHit("b", .8)), List.of(new RecallHit("b", 999), new RecallHit("c", 500)), 60, .5);
        assertThat(hits).extracting(RecallHit::assetId).containsExactly("b", "a", "c");
        assertThat(hits.get(0).score()).isCloseTo(.5 / 62 + .5 / 61, within(1e-12));
        assertThat(hits.get(1).score()).isCloseTo(.5 / 61, within(1e-12));
    }
    @Test @DisplayName("同路重复只计首次名次，缺失另一通道贡献0")
    void deduplicatesRanks() {
        var hits = fusion.fuse(List.of(new RecallHit("a", 1), new RecallHit("a", 2), new RecallHit("b", 3)), List.of(), 60, .5);
        assertThat(hits).hasSize(2); assertThat(hits.get(1).score()).isCloseTo(.5 / 62, within(1e-12));
    }
    @Test @DisplayName("零权重通道不产生零分候选，融合结果最多50项")
    void weightsAndLimit() {
        assertThat(fusion.fuse(List.of(new RecallHit("a", 1)), List.of(new RecallHit("b", 2)), 60, 1)).extracting(RecallHit::assetId).containsExactly("b");
        var many = java.util.stream.IntStream.range(0, 70).mapToObj(i -> new RecallHit("a" + i, i)).toList();
        assertThat(fusion.fuse(many, List.of(), 60, .5)).hasSize(50);
    }
}
