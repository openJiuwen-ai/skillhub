package com.openjiuwen.distribution.download;

import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import lombok.Getter;
import lombok.Setter;

/** 下载流水分页参数；仅接收页码和条数，不提供改变全局总数的筛选条件。 */
@Getter
@Setter
public class DownloadEventQuery {
    /** 从1开始，省略或非正数采用公共默认页码。 */
    private Long pageNum;
    /** 默认10，超过公共单页上限时按100条处理。 */
    private Long pageSize;

    /** 复用公共页码归一化规则。 */
    public long normalizedPageNum() {
        return PaginationConstants.normalizePageNum(pageNum);
    }

    /** 复用公共每页条数及上限规则。 */
    public long normalizedPageSize() {
        return PaginationConstants.normalizePageSize(pageSize);
    }

    /** 在交给分页插件前校验偏移，避免极大页码导致long溢出。 */
    public void validatePagination() {
        try {
            Math.multiplyExact(normalizedPageNum() - 1, normalizedPageSize());
        } catch (ArithmeticException ex) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "分页偏移超过支持范围");
        }
    }
}
