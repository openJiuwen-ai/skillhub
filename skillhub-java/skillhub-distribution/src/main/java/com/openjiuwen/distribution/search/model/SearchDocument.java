package com.openjiuwen.distribution.search.model;

import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.Visibility;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** 构建端交给公共客户端的派生文档；不包含身份、权限、业务状态或代码。 */
public record SearchDocument(String assetId, AssetType assetType, Visibility visibility, String categoryId, String tags,
                             String versionId, String textHash, String modelVersion, String retrievalText, long updatedAt) {
    /** Milvus的VARCHAR按UTF-8字节限制；正文摘要必须与实际向量化输入一致。 */
    public SearchDocument {
        Objects.requireNonNull(assetType); Objects.requireNonNull(visibility);
        if (!id(assetId) || !id(versionId) || categoryId == null || !categoryId.isEmpty() && !id(categoryId)
                || tags == null || bytes(tags) > 1024 || modelVersion == null || modelVersion.isBlank() || bytes(modelVersion) > 64
                || retrievalText == null || retrievalText.isBlank() || retrievalText.length() > 32768
                || !sha256(retrievalText).equals(textHash) || updatedAt < 0) throw new IllegalArgumentException("索引文档字段不合法");
    }
    /** 共享ID字段不允许控制字符或分隔符。 */
    private static boolean id(String value) { return value != null && value.matches("[A-Za-z0-9_-]{1,50}"); }
    /** 与Milvus字符串长度语义一致。 */
    private static int bytes(String value) { return value.getBytes(StandardCharsets.UTF_8).length; }
    /** 正文规范化由构建端完成，本工具只对最终UTF-8字节计算SHA-256。 */
    public static String sha256(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException("SHA-256不可用", ex); }
    }
}
