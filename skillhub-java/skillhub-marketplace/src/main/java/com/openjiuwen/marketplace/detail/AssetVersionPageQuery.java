package com.openjiuwen.marketplace.detail;

import com.openjiuwen.common.constant.PaginationConstants;
import com.openjiuwen.common.error.*;
import lombok.Getter;
import lombok.Setter;

/** 版本分页仅接受页码及条数，不接受用户ID、角色、授权范围或管理标记。 */
@Getter
@Setter
public class AssetVersionPageQuery {
    /** 默认1，非正值按公共规则归一化。 */
    private Long pageNum;
    /** 默认10，公共上限100。 */
    private Long pageSize;
    /** 复用公共页码规则。 */
    public long number() { return PaginationConstants.normalizePageNum(pageNum); }
    /** 复用公共每页数量规则。 */
    public long size() { return PaginationConstants.normalizePageSize(pageSize); }
    /** 拒绝超出long支持范围的偏移，避免分页乘法溢出后回到首屏。 */
    public void validateOffset() {
        try { Math.multiplyExact(number() - 1, size()); }
        catch (ArithmeticException failure) { throw new BizException(CommonErrorCode.PARAM_INVALID, "分页偏移超过支持范围"); }
    }
}
