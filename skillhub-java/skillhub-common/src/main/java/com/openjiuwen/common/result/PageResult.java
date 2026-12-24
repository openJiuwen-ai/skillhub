package com.openjiuwen.common.result;

import lombok.Getter;

import java.io.Serializable;
import java.util.Collections;
import java.util.List;

/**
 * 统一分页响应体，通常作为 {@code Result.data} 返回。
 *
 * <p>总页数由 total / pageSize 实时计算，避免 setter 调用顺序导致的字段不一致。
 */
@Getter
public class PageResult<T> implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 当前页数据 */
    private List<T> records;

    /** 总记录数 */
    private long total;

    /** 当前页码，从 1 开始 */
    private long pageNum;

    /** 每页条数 */
    private long pageSize;

    /**
     * 创建空分页对象。
     */
    public PageResult() {
        this.records = Collections.emptyList();
        this.pageNum = 1L;
        this.pageSize = 1L;
    }

    /**
     * 创建分页响应，非法分页参数会被规范化。
     *
     * @param records  当前页数据
     * @param total    总记录数
     * @param pageNum  当前页码
     * @param pageSize 每页条数
     */
    public PageResult(List<T> records, long total, long pageNum, long pageSize) {
        this.records = records != null ? records : Collections.emptyList();
        this.total = Math.max(total, 0L);
        this.pageNum = Math.max(pageNum, 1L);
        this.pageSize = Math.max(pageSize, 1L);
    }

    /**
     * 构造分页响应。
     *
     * @param records  当前页数据
     * @param total    总记录数
     * @param pageNum  当前页码
     * @param pageSize 每页条数
     * @param <T>      数据类型
     * @return 分页响应
     */
    public static <T> PageResult<T> of(List<T> records, long total, long pageNum, long pageSize) {
        return new PageResult<>(records, total, pageNum, pageSize);
    }

    /**
     * 构造空分页响应。
     *
     * @param pageNum  当前页码
     * @param pageSize 每页条数
     * @param <T>      数据类型
     * @return 空分页响应
     */
    public static <T> PageResult<T> empty(long pageNum, long pageSize) {
        return new PageResult<>(Collections.emptyList(), 0L, pageNum, pageSize);
    }

    /**
     * 设置当前页数据，null 转为空列表。
     *
     * @param records 当前页数据
     */
    public void setRecords(List<T> records) {
        this.records = records != null ? records : Collections.emptyList();
    }

    /**
     * 设置总记录数，负数按 0 处理。
     *
     * @param total 总记录数
     */
    public void setTotal(long total) {
        this.total = Math.max(total, 0L);
    }

    /**
     * 设置当前页码，小于 1 时按 1 处理。
     *
     * @param pageNum 当前页码
     */
    public void setPageNum(long pageNum) {
        this.pageNum = Math.max(pageNum, 1L);
    }

    /**
     * 设置每页条数，小于 1 时按 1 处理。
     *
     * @param pageSize 每页条数
     */
    public void setPageSize(long pageSize) {
        this.pageSize = Math.max(pageSize, 1L);
    }

    /**
     * 获取总页数（派生字段，不单独存储）。
     *
     * @return 总页数
     */
    public long getPages() {
        return (total + pageSize - 1) / pageSize;
    }
}
