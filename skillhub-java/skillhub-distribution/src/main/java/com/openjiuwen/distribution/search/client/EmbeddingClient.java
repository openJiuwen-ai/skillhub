package com.openjiuwen.distribution.search.client;

import java.time.Duration;
import java.util.List;

/** 模型服务适配契约，输出按输入顺序排列并完成L2归一化。 */
public interface EmbeddingClient {
    /** 批量构建采用配置期限，空输入返回空列表。 */
    List<List<Float>> embed(List<String> texts);
    /** 在线查询以剩余期限覆盖批量期限，整个响应体接收受同一预算限制。 */
    List<List<Float>> embed(List<String> texts, Duration timeout);
}
