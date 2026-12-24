package com.openjiuwen.common.constant;

/**
 * 分页公共常量。
 */
public final class PaginationConstants {

    /** 默认页码 */
    public static final long DEFAULT_PAGE_NUM = 1L;

    /** 默认每页条数 */
    public static final long DEFAULT_PAGE_SIZE = 10L;

    /** 每页条数上限，超过时按上限处理 */
    public static final long MAX_PAGE_SIZE = 100L;

    /** 工具类禁止实例化。 */
    private PaginationConstants() {
    }

    /**
     * 规范化页码，小于 1 时取默认值。
     */
    public static long normalizePageNum(Long pageNum) {
        return pageNum == null || pageNum < 1 ? DEFAULT_PAGE_NUM : pageNum;
    }

    /**
     * 规范化每页条数，区间为 [1, MAX_PAGE_SIZE]。
     */
    public static long normalizePageSize(Long pageSize) {
        if (pageSize == null || pageSize < 1) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }
}
