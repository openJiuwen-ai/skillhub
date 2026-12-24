package com.openjiuwen.distribution.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.distribution.search.config.SearchProperties;
import com.openjiuwen.distribution.search.model.SearchDocument;
import com.openjiuwen.common.enums.*;

/** 仅用于自动测试的文本与小维度模型，真实服务测试另行显式启用。 */
public final class SearchTestData {
    private SearchTestData() { }
    /** 小维度便于核对真实计算，默认测试地址不指向内网服务。 */
    public static SearchProperties properties() {
        var props = new SearchProperties(); props.setDimensions(2); props.setEmbeddingModel("test-model");
        props.setEmbeddingEndpoint("http://127.0.0.1:1/v1/embeddings"); props.setMilvusUri("http://127.0.0.1:1"); return props;
    }
    /** 沿用Jackson和公共枚举自身的编码约定。 */
    public static ObjectMapper mapper() { return new ObjectMapper().findAndRegisterModules(); }
    /** 公开Skill文档，摘要由最终文本计算。 */
    public static SearchDocument document(String id, String text) { return document(id, text, Visibility.PUBLIC, "v1"); }
    /** 指定版本与可见性，用于复用向量但刷新标量的回归。 */
    public static SearchDocument document(String id, String text, Visibility visibility, String version) {
        return new SearchDocument(id, AssetType.SKILL, visibility, "c1", "SQL,审核", version, SearchDocument.sha256(text), "test-model", text, 1700000000000L);
    }
}
