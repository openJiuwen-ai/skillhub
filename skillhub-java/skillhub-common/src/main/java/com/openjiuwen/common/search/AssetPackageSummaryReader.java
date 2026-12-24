package com.openjiuwen.common.search;

import java.io.InputStream;

/** 跨模块安全读取已发布包中的可选manifest.summary；实现归资产包校验模块，不暴露脚本或配置。 */
public interface AssetPackageSummaryReader {
    /** 复用ZIP安全管线并核对完整性；输入流由调用方关闭，无清单/无摘要返回空串。 */
    String read(InputStream input, String expectedName, long expectedSize, String expectedSha256);
}
