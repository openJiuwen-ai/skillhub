package com.openjiuwen.marketplace.review.engine;

/**
 * 单个扫描节点的执行结果。
 *
 * @param success 是否执行成功
 * @param verdict 成功时的扫描结论文本
 * @param error   失败时的错误信息
 */
public record ScanNodeResult(boolean success, String verdict, String error) {

    /**
     * 构造成功结果。
     *
     * @param verdict 扫描结论文本
     * @return 成功结果
     */
    public static ScanNodeResult success(String verdict) {
        return new ScanNodeResult(true, verdict, null);
    }

    /**
     * 构造失败结果。
     *
     * @param error 错误信息
     * @return 失败结果
     */
    public static ScanNodeResult failure(String error) {
        return new ScanNodeResult(false, null, error);
    }
}
