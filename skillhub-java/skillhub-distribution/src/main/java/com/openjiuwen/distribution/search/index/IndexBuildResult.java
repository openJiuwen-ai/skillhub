package com.openjiuwen.distribution.search.index;

/** 构建完成回执；不返回对象桶地址、正文、向量或凭据。计数表示本次处理的资产数量。 */
public record IndexBuildResult(String buildId, String mode, long indexed, long embedded, long reused, long deleted,
                               String modelVersion, int dimensions) { }
