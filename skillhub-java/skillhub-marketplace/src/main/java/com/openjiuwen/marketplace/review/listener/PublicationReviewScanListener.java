package com.openjiuwen.marketplace.review.listener;

import com.openjiuwen.common.publication.AssetPublicationSubmittedEvent;
import com.openjiuwen.marketplace.review.service.ReviewWorkflowService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** 上传送审提交后派发已有审核记录；扫描异步执行，投递失败由持久化记录和补偿任务恢复。 */
@Component
@Slf4j
@RequiredArgsConstructor
public class PublicationReviewScanListener {
    private final ReviewWorkflowService reviews;

    /**
     * 只在上传事务成功提交后投递，事务外事件及回滚事件均不触发扫描。
     * @param event 上传时已登记的审核记录及版本标识，不在此重复调用submit创建审核记录
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = false)
    public void onSubmitted(AssetPublicationSubmittedEvent event) {
        try {
            // 此方法只投递到现有线程池；记录级分布式锁和本地去重均由审核服务统一负责。
            reviews.dispatchPendingScan(event.reviewRecordId());
        } catch (RuntimeException failure) {
            // 数据库已经提交，不能将投递失败冒充上传失败；保留pending扫描供原补偿任务重试。
            log.warn("送审扫描派发失败，等待补偿 reviewId={} exceptionType={}",
                    event.reviewRecordId(), failure.getClass().getSimpleName());
        }
    }
}
