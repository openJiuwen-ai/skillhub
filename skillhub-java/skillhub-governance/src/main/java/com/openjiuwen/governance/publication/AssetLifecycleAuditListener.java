package com.openjiuwen.governance.publication;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.id.UlidGenerator;
import com.openjiuwen.common.publication.AssetLifecycleChangedEvent;
import com.openjiuwen.governance.entity.AuditLogs;
import com.openjiuwen.governance.service.AuditLogsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.LocalDateTime;

/** 治理模块独占资产生命周期审计写入，与资产状态共同提交或回滚，不更新历史记录。 */
@Component
@RequiredArgsConstructor
public class AssetLifecycleAuditListener {
    private final AuditLogsService audits;
    private final UsersService users;

    /** 将真实转换映射成审计动作并通过可信操作者ID补全名称；历史空身份事件不伪造操作者。 */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onChange(AssetLifecycleChangedEvent event) {
        var operation = operation(event);
        var operator = event.operatorId() == null ? null : users.getById(event.operatorId());
        boolean saved = audits.save(AuditLogs.builder().auditId(UlidGenerator.next())
                .objectType(AuditObjectType.ASSET.getCode()).objectId(event.assetId()).objectName(event.displayName())
                .objectPackage(event.name()).operationType(operation.getCode()).status(AuditStatus.SUCCESS.getCode())
                .operatorId(event.operatorId()).operatorName(operator == null ? null : operator.getName())
                .source(AuditSource.API.getCode()).createTime(LocalDateTime.now(TimeConstants.ZONE)).build());
        if (!saved) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "资产生命周期变更审计保存失败");
    }

    /** 独立校验审计事件，禁止重复或非法转换被记为成功操作。 */
    private AuditOperationType operation(AssetLifecycleChangedEvent event) {
        if (event.previousLifecycle() == Lifecycle.PUBLISHED && event.lifecycle() == Lifecycle.OFFLINE) return AuditOperationType.ASSET_OFFLINE;
        if (event.previousLifecycle() == Lifecycle.OFFLINE && event.lifecycle() == Lifecycle.PUBLISHED) return AuditOperationType.ASSET_RESTORE;
        if (event.previousLifecycle() == Lifecycle.PUBLISHED && event.lifecycle() == Lifecycle.DEPRECATED) return AuditOperationType.ASSET_DEPRECATE;
        throw new BizException(CommonErrorCode.CONFLICT, "资产审计事件状态转换不合法");
    }
}
