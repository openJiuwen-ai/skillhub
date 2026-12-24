package com.openjiuwen.governance.publication;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.id.UlidGenerator;
import com.openjiuwen.common.publication.VersionDeletedEvent;
import com.openjiuwen.governance.entity.AuditLogs;
import com.openjiuwen.governance.service.AuditLogsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.*;
import java.time.LocalDateTime;

/** 删除前快照作为独立审计保留；审计失败回滚业务删除，不在此访问对象存储。 */
@Component
@RequiredArgsConstructor
public class VersionDeleteAuditListener {
    private final AuditLogsService audits;
    private final UsersService users;

    /** 通过可信操作者ID补全审计名称；后台清理和历史空身份事件不以原发布者冒充操作人。 */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onDelete(VersionDeletedEvent event) {
        if (event.draftCleanup() && event.operatorId() != null) {
            throw new BizException(CommonErrorCode.CONFLICT, "后台草稿清理不能冒用用户身份");
        }
        var operator = event.operatorId() == null ? null : users.getById(event.operatorId());
        boolean saved = audits.save(AuditLogs.builder().auditId(UlidGenerator.next()).objectType(AuditObjectType.ASSET.getCode())
                .objectId(event.assetId()).objectName(event.displayName()).objectPackage(event.name()).objectVersion(event.version())
                .operationType((event.draftCleanup() ? AuditOperationType.DRAFT_CLEANUP : AuditOperationType.VERSION_DELETE).getCode()).status(AuditStatus.SUCCESS.getCode())
                .operatorId(event.operatorId()).operatorName(operator == null ? null : operator.getName())
                .source((event.draftCleanup() ? AuditSource.SYSTEM : AuditSource.API).getCode())
                .createTime(LocalDateTime.now(TimeConstants.ZONE)).build());
        if (!saved) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "版本删除审计保存失败");
    }
}
