package com.openjiuwen.distribution.search.retrieval;

import com.openjiuwen.distribution.search.model.RecallHit;
import org.springframework.stereotype.Component;
import java.util.*;

/** 排名融合不比较两路原始分数，缺失一路的资产只计实际命中的贡献。 */
@Component
public class RrfFusionService {
    /** 排名从1开始，稳定去重后最多50项；相同融合分数按资产ID保证顺序稳定。 */
    public List<RecallHit> fuse(List<RecallHit> vector, List<RecallHit> bm25, int k, double bm25Weight) {
        if (k < 1 || !Double.isFinite(bm25Weight) || bm25Weight < 0 || bm25Weight > 1) throw new IllegalArgumentException("RRF参数不合法");
        Map<String, Double> scores = new HashMap<>();
        add(scores, vector, k, 1 - bm25Weight); add(scores, bm25, k, bm25Weight);
        return scores.entrySet().stream().map(entry -> new RecallHit(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingDouble(RecallHit::score).reversed().thenComparing(RecallHit::assetId)).limit(50).toList();
    }
    /** 重复ID仅按首次名次计分；零权重通道不产生零分候选。 */
    private void add(Map<String, Double> scores, List<RecallHit> hits, int k, double weight) {
        if (weight == 0) return;
        Set<String> seen = new HashSet<>(); int rank = 0;
        for (var hit : hits.stream().limit(50).toList()) if (seen.add(hit.assetId())) scores.merge(hit.assetId(), weight / (k + ++rank), Double::sum);
    }
}
