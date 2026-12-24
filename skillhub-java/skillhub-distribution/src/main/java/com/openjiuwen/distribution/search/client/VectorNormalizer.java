package com.openjiuwen.distribution.search.client;

import com.openjiuwen.common.error.*;
import java.util.*;

/** 向量维度和数值检查，写入与查询统一L2归一化，禁止伪造或补零维度。 */
public final class VectorNormalizer {
    /** 工具类禁止实例化。 */
    private VectorNormalizer() { }
    /** 零向量、NaN、无穷值、缺项均视为依赖异常。 */
    public static List<Float> normalize(List<? extends Number> values, int dimensions) {
        if (values == null || values.size() != dimensions || dimensions < 1) throw invalid();
        double norm = 0;
        for (var value : values) {
            if (value == null || !Double.isFinite(value.doubleValue())) throw invalid();
            norm = Math.hypot(norm, value.doubleValue());
        }
        if (!Double.isFinite(norm) || norm == 0) throw invalid();
        List<Float> result = new ArrayList<>(dimensions);
        for (var value : values) result.add((float) (value.doubleValue() / norm));
        return List.copyOf(result);
    }
    /** 不回显模型响应内容。 */
    private static BizException invalid() { return new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "向量维度或数值不合法"); }
}
