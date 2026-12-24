package com.openjiuwen.governance.publication;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.id.UlidGenerator;
import com.openjiuwen.common.publication.AssetPublicationSubmittedEvent;
import com.openjiuwen.governance.entity.*;
import com.openjiuwen.governance.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.*;
import java.time.LocalDateTime;

/** 发布审计和作者通知由归属模块写入，与原事务共同提交或回滚，提交后对外可见。 */
@Component
@RequiredArgsConstructor
public class PublicationGovernanceListener {
    private final AuditLogsService audits;
    private final SiteNotificationsService notifications;
    private final UsersService users;

    /** 受理审计不表示已经审核通过，不在此调用外部通知渠道。 */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onPublication(AssetPublicationSubmittedEvent event) {
        var now = LocalDateTime.now(TimeConstants.ZONE);
        var publisher = users.getById(event.publisherId());
        boolean auditSaved = audits.save(AuditLogs.builder().auditId(UlidGenerator.next()).objectType(AuditObjectType.ASSET.getCode())
                .objectId(event.assetId()).objectName(event.displayName()).objectPackage(event.name()).objectVersion(event.version())
                .operationType(AuditOperationType.PUBLISH.getCode()).status(AuditStatus.SUCCESS.getCode()).operatorId(event.publisherId())
                .operatorName(publisher == null ? null : publisher.getName()).source(AuditSource.API.getCode()).createTime(now).build());
        boolean notificationSaved = notifications.save(SiteNotifications.builder().notificationId(UlidGenerator.next()).userId(event.publisherId())
                .type(NotificationType.REVIEW.getCode()).title("资产版本已提交审核")
                .content(event.name() + " " + event.version() + " 已受理，等待内置扫描及后续审核。")
                .isRead(0).createTime(now).build());
        if (!auditSaved || !notificationSaved) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "发布审计或通知保存失败");
    }
}
