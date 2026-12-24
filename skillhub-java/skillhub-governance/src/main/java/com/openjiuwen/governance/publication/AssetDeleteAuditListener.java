package com.openjiuwen.governance.publication;

import com.openjiuwen.common.constant.TimeConstants;
import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.AuditObjectType;
import com.openjiuwen.common.enums.AuditOperationType;
import com.openjiuwen.common.enums.AuditSource;
import com.openjiuwen.common.enums.AuditStatus;
import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.id.UlidGenerator;
import com.openjiuwen.common.publication.AssetDeletedEvent;
import com.openjiuwen.governance.entity.AuditLogs;
import com.openjiuwen.governance.service.AuditLogsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.LocalDateTime;

/** 整体资产删除保留删除前名称及真实操作者；审计与删除共用事务，失败阻止提交。 */
@Component
@RequiredArgsConstructor
public class AssetDeleteAuditListener {
    private final AuditLogsService audits;
    private final UsersService users;

    /** 独立记录asset_delete操作，不伪造某个版本号，也不删除原有审核历史和审计。 */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onDelete(AssetDeletedEvent event) {
        if (event.operatorId() == null || event.operatorId().isBlank()) {
            throw new BizException(CommonErrorCode.UNAUTHORIZED);
        }
        var operator = users.getById(event.operatorId());
        boolean saved = audits.save(AuditLogs.builder().auditId(UlidGenerator.next()).objectType(AuditObjectType.ASSET.getCode())
                .objectId(event.assetId()).objectName(event.displayName()).objectPackage(event.name())
                .operationType(AuditOperationType.ASSET_DELETE.getCode()).status(AuditStatus.SUCCESS.getCode())
                .operatorId(event.operatorId()).operatorName(operator == null ? null : operator.getName())
                .source(AuditSource.API.getCode()).createTime(LocalDateTime.now(TimeConstants.ZONE)).build());
        if (!saved) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "资产删除审计保存失败");
    }
}
