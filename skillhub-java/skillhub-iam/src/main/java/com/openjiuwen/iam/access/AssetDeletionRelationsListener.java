package com.openjiuwen.iam.access;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.iam.entity.*;
import com.openjiuwen.iam.service.*;
import com.openjiuwen.common.publication.VersionDeletedEvent;
import com.openjiuwen.common.publication.AssetDeletedEvent;
import com.openjiuwen.common.error.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.*;

/** 整个资产删除时由授权归属模块清理关联；仅删部分版本时按设计保留授权行并由读取解析失效。 */
@Component
@RequiredArgsConstructor
public class AssetDeletionRelationsListener {
    private final MarketGroupSkillGrantsService grants;
    private final MarketGroupAssetApprovalsService approvals;

    /** 与原删除事务共同提交，异常使资产、版本和关系一并回滚，不影响群组或成员。 */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onDelete(VersionDeletedEvent event) {
        if (!event.assetDeleted()) return;
        clearAssetRelations(event.assetId());
    }

    /** 资产级删除包括无版本资产，复用同一事务清理授权及审批，不依赖最后版本事件。 */
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onAssetDelete(AssetDeletedEvent event) {
        clearAssetRelations(event.assetId());
    }

    /** 版本及整体删除只清理目标资产的关系，不删除群组、成员或密钥。 */
    private void clearAssetRelations(String assetId) {
        removeRows(grants, Wrappers.<MarketGroupSkillGrants>lambdaQuery().eq(MarketGroupSkillGrants::getAssetId, assetId));
        removeRows(approvals, Wrappers.<MarketGroupAssetApprovals>lambdaQuery().eq(MarketGroupAssetApprovals::getAssetId, assetId));
    }

    /** 不删除群组、成员或密钥；有残留关系时拒绝原事务提交。 */
    private <T> void removeRows(IService<T> service, Wrapper<T> condition) {
        service.remove(condition);
        if (service.count(condition) != 0) throw new BizException(CommonErrorCode.INTERNAL_ERROR, "资产授权或审批清理未完成");
    }
}
