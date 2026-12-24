package com.openjiuwen.governance.publication;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.id.UlidGenerator;
import com.openjiuwen.common.publication.VersionLifecycleChangedEvent;
import com.openjiuwen.governance.entity.AuditLogs;
import com.openjiuwen.governance.service.AuditLogsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.*;
import java.time.LocalDateTime;

/** 治理模块独占版本下架/恢复审计写入；随版本事务一起提交或回滚，不发送送审通知。 */
@Component
@RequiredArgsConstructor
public class VersionLifecycleAuditListener {
    private final AuditLogsService audits;
    private final UsersService users;

    /** 根据真实操作者ID补全用户名称，兼容历史空身份事件，不把资产发布者冒充为操作者。 */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onChange(VersionLifecycleChangedEvent event) {
        boolean offline = event.previousResult() == PublishResult.SUCCESS && event.publishResult() == PublishResult.OFFLINE;
        boolean restore = event.previousResult() == PublishResult.OFFLINE && event.publishResult() == PublishResult.SUCCESS;
        if (!offline && !restore) throw new BizException(CommonErrorCode.CONFLICT, "版本审计事件状态转换不合法");
        var operator = event.operatorId() == null ? null : users.getById(event.operatorId());
        boolean saved = audits.save(AuditLogs.builder().auditId(UlidGenerator.next()).objectType(AuditObjectType.ASSET.getCode())
                .objectId(event.assetId()).objectName(event.displayName()).objectPackage(event.name()).objectVersion(event.version())
                .operationType((offline ? AuditOperationType.VERSION_OFFLINE : AuditOperationType.VERSION_RESTORE).getCode())
                .status(AuditStatus.SUCCESS.getCode()).operatorId(event.operatorId()).operatorName(operator == null ? null : operator.getName())
                .source(AuditSource.API.getCode()).createTime(LocalDateTime.now(TimeConstants.ZONE)).build());
        if (!saved) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "版本下架或恢复审计保存失败");
    }
}
