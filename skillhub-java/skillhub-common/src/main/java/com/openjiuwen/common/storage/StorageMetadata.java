package com.openjiuwen.common.storage;

import java.util.Map;
import java.time.Instant;

/** 对象存储元数据，不含桶凭证或预签名地址。 */
public record StorageMetadata(long size, String contentType, String etag, Instant modifiedAt, Map<String, String> attributes) {
    /** 防御性复制元数据，避免调用方修改已获取的结果。 */
    public StorageMetadata {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }
}
