package com.openjiuwen.governance.publication;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.entity.Users;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.AuditObjectType;
import com.openjiuwen.common.enums.AuditOperationType;
import com.openjiuwen.common.enums.AuditSource;
import com.openjiuwen.common.enums.AuditStatus;
import com.openjiuwen.common.enums.NotificationType;
import com.openjiuwen.common.enums.ReviewStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.id.UlidGenerator;
import com.openjiuwen.common.publication.ReviewDecisionEvent;
import com.openjiuwen.governance.entity.AuditLogs;
import com.openjiuwen.governance.entity.SiteNotifications;
import com.openjiuwen.governance.service.AuditLogsService;
import com.openjiuwen.governance.service.SiteNotificationsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.LocalDateTime;

/**
 * 审核决策治理监听器：在审核决策事务提交前写审计日志和发布者站内通知。
 *
 * <p>与审核状态、版本状态、历史快照共用同一事务，任一治理写入失败都会回滚审核决策。</p>
 */
@Component
@RequiredArgsConstructor
public class ReviewGovernanceListener {

    private final AuditLogsService audits;
    private final SiteNotificationsService notifications;
    private final UsersService users;

    /**
     * 处理人工审核通过/驳回事件。
     *
     * @param event 审核决策事件
     */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onReviewDecision(ReviewDecisionEvent event) {
        if (event == null || (event.decision() != ReviewStatus.APPROVED
                && event.decision() != ReviewStatus.REJECTED)) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "审核决策事件状态不合法");
        }
        var now = LocalDateTime.now(TimeConstants.ZONE);
        boolean approved = event.decision() == ReviewStatus.APPROVED;
        Users reviewer = event.reviewerId() == null ? null : users.getById(event.reviewerId());
        boolean auditSaved = audits.save(AuditLogs.builder()
                .auditId(UlidGenerator.next())
                .objectType(AuditObjectType.REVIEW.getCode())
                .objectId(event.reviewRecordId())
                .objectName(event.displayName())
                .objectPackage(event.assetName())
                .objectVersion(event.version())
                .operationType((approved ? AuditOperationType.REVIEW_APPROVE
                        : AuditOperationType.REVIEW_REJECT).getCode())
                .status(AuditStatus.SUCCESS.getCode())
                .operatorId(event.reviewerId())
                .operatorName(reviewer == null ? null : reviewer.getName())
                .source(AuditSource.API.getCode())
                .createTime(now)
                .build());
        String title = approved ? "资产审核通过" : "资产审核驳回";
        String content = approved
                ? event.assetName() + " " + event.version() + " 已通过审核并发布。"
                : event.assetName() + " " + event.version() + " 未通过审核，原因："
                + (event.rejectReason() == null ? "" : event.rejectReason());
        boolean notificationSaved = notifications.save(SiteNotifications.builder()
                .notificationId(UlidGenerator.next())
                .userId(event.publisherId())
                .type(NotificationType.REVIEW.getCode())
                .title(title)
                .content(content)
                .isRead(0)
                .createTime(now)
                .build());
        if (!auditSaved || !notificationSaved) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "审核决策审计或通知保存失败");
        }
    }
}
