package com.openjiuwen.marketplace.review.engine;

import com.openjiuwen.common.enums.ModerationStatus;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.enums.ScanStatus;
import com.openjiuwen.common.enums.StringCodeEnums;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;

/**
 * 审核状态机规则：校验审核记录、扫描记录与版本审核状态的合法迁移。
 *
 * <p>审核记录：scanning → pending → approved / rejected；
 * 内置扫描失败时允许审核记录由 scanning 直接进入 rejected，但该方法只由内置扫描失败处理流程显式放行；
 * 扫描记录：pending → running → done / failed，外部扫描失败后可重试回到 running；
 * 版本：草稿 / 待审 / 驳回状态可送审进入待审，通过后不可重复送审。
 */
public final class ReviewStateMachine {

    /**
     * 工具类禁止实例化。
     */
    private ReviewStateMachine() {
    }

    /**
     * 校验版本是否允许送审。
     *
     * @param status 版本当前审核状态
     */
    public static void assertCanSubmit(ModerationStatus status) {
        if (status == ModerationStatus.APPROVED) {
            throw new BizException(CommonErrorCode.CONFLICT, "已通过审核的版本不可重复送审");
        }
    }

    /**
     * 校验版本是否允许人工审核决策。
     *
     * @param status 版本当前审核状态
     */
    public static void assertCanDecide(ModerationStatus status) {
        if (status != ModerationStatus.PENDING) {
            throw new BizException(CommonErrorCode.CONFLICT, "版本当前状态不允许人工审核: "
                    + (status == null ? "null" : status.getCode()));
        }
    }

    /**
     * 校验并执行审核记录状态迁移，不包含内置扫描失败时从扫描中直接驳回的例外。
     *
     * @param current 当前状态
     * @param target  目标状态
     */
    public static void transitionReview(ReviewStatus current, ReviewStatus target) {
        transitionReview(current, target, false);
    }

    /**
     * 校验并执行审核记录状态迁移。
     *
     * @param current             当前状态
     * @param target              目标状态
     * @param allowScanningReject 是否允许内置扫描失败后由 scanning 直接进入 rejected
     */
    public static void transitionReview(ReviewStatus current, ReviewStatus target, boolean allowScanningReject) {
        boolean allowed = (current == ReviewStatus.SCANNING && target == ReviewStatus.PENDING)
                || (current == ReviewStatus.PENDING
                && (target == ReviewStatus.APPROVED || target == ReviewStatus.REJECTED))
                || (allowScanningReject && current == ReviewStatus.SCANNING && target == ReviewStatus.REJECTED);
        if (!allowed) {
            throw new BizException(CommonErrorCode.CONFLICT, "审核状态不允许从 "
                    + codeOf(current) + " 变更为 " + codeOf(target));
        }
    }

    /**
     * 校验并执行扫描记录状态迁移。
     *
     * @param current 当前状态
     * @param target  目标状态
     */
    public static void transitionScan(ScanStatus current, ScanStatus target) {
        boolean allowed = (current == ScanStatus.PENDING && target == ScanStatus.RUNNING)
                || (current == ScanStatus.RUNNING
                && (target == ScanStatus.DONE || target == ScanStatus.FAILED))
                || (current == ScanStatus.FAILED && target == ScanStatus.RUNNING);
        if (!allowed) {
            throw new BizException(CommonErrorCode.CONFLICT, "扫描状态不允许从 "
                    + codeOf(current) + " 变更为 " + codeOf(target));
        }
    }

    /**
     * 按编码解析审核记录状态。
     *
     * @param code 状态编码
     * @return 审核状态
     */
    public static ReviewStatus reviewStatus(String code) {
        ReviewStatus status = StringCodeEnums.fromCodeOrNull(ReviewStatus.class, code);
        if (status == null) {
            throw new BizException(CommonErrorCode.CONFLICT, "未知的审核状态: " + code);
        }
        return status;
    }

    /**
     * 按编码解析扫描状态。
     *
     * @param code 状态编码
     * @return 扫描状态
     */
    public static ScanStatus scanStatus(String code) {
        ScanStatus status = StringCodeEnums.fromCodeOrNull(ScanStatus.class, code);
        if (status == null) {
            throw new BizException(CommonErrorCode.CONFLICT, "未知的扫描状态: " + code);
        }
        return status;
    }

    /**
     * 按编码解析版本审核状态。
     *
     * @param code 状态编码
     * @return 版本审核状态
     */
    public static ModerationStatus moderationStatus(String code) {
        ModerationStatus status = StringCodeEnums.fromCodeOrNull(ModerationStatus.class, code);
        if (status == null) {
            throw new BizException(CommonErrorCode.CONFLICT, "未知的版本审核状态: " + code);
        }
        return status;
    }

    /**
     * 获取状态编码，null 安全。
     *
     * @param status 状态枚举
     * @return 状态编码
     */
    private static String codeOf(ReviewStatus status) {
        return status == null ? "null" : status.getCode();
    }

    /**
     * 获取扫描状态编码，null 安全。
     *
     * @param status 扫描状态枚举
     * @return 状态编码
     */
    private static String codeOf(ScanStatus status) {
        return status == null ? "null" : status.getCode();
    }
}
