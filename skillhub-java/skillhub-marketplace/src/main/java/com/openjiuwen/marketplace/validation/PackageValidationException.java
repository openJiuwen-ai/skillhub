package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.log.SensitiveMasker;
import lombok.Getter;

/** 包校验失败统一使用 422/10014，保持现有 Result 错误协议，内部保留可定位问题。 */
@Getter
public class PackageValidationException extends BizException {
    private static final long serialVersionUID = 1L;
    /** 不含原始凭据和配置正文的问题。 */
    private final ValidationIssue issue;

    /** 构造安全错误提示，禁止直接拼接解析器异常或未脱敏的文件正文。 */
    public PackageValidationException(String rule, String file, String field, String message) {
        super(CommonErrorCode.PACKAGE_STRUCTURE_INVALID,
                SensitiveMasker.maskText("[" + rule + "] " + file + " " + field + " " + message));
        this.issue = new ValidationIssue(rule, SensitiveMasker.maskText(file), field, SensitiveMasker.maskText(message));
    }
}
