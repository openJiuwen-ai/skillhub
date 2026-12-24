package com.openjiuwen.marketplace.review.support;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import com.openjiuwen.common.redis.DistributedLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 审核及资产发布写操作分布式锁辅助组件。
 *
 * <p>审核写操作需要覆盖事务提交窗口：事务内获取锁后，通过事务同步在提交/回滚完成后释放；
 * 非事务场景在 finally 中立即释放。锁租约与审核扫描共用同一配置，并带看门狗自动续期。
 */
@Component
public class ReviewOperationLockGuard {

    private final DistributedLock distributedLock;
    private final long lockTtlMs;

    /**
     * 构造审核写操作锁辅助组件。
     *
     * @param distributedLock 公共分布式锁
     * @param lockTtlMs       锁租约（毫秒）
     */
    public ReviewOperationLockGuard(DistributedLock distributedLock,
                                    @Value("${skillhub.review.scan.lock-ttl-ms:60000}") long lockTtlMs) {
        this.distributedLock = distributedLock;
        this.lockTtlMs = Math.max(lockTtlMs, 3000L);
    }

    /**
     * 尝试获取审核写操作锁，失败抛出业务冲突异常。
     *
     * @param key 锁 key
     * @return 锁持有标识
     */
    public String lockOrThrow(String key) {
        return lockOrThrow(key, "审核操作正在处理中，请稍后重试");
    }

    /**
     * 尝试取得带续期的写锁，由业务给出竞争时的提示。
     *
     * @param key 锁 key
     * @param busyMessage 锁被占用时的提示
     * @return 锁持有标识
     */
    public String lockOrThrow(String key, String busyMessage) {
        String value = distributedLock.tryLockAutoRenewal(key, lockTtlMs);
        if (value == null) {
            throw new BizException(CommonErrorCode.CONFLICT, busyMessage);
        }
        return value;
    }

    /**
     * 释放锁；事务内注册到事务完成回调，确保事务提交/回滚后再释放。
     *
     * @param key   锁 key
     * @param value 锁持有标识
     */
    public void unlockAfterTransaction(String key, String value) {
        if (value == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    distributedLock.unlockAutoRenewal(key, value);
                }
            });
        } else {
            unlockNow(key, value);
        }
    }

    /**
     * 立即释放锁。
     *
     * @param key   锁 key
     * @param value 锁持有标识
     */
    public void unlockNow(String key, String value) {
        if (value != null) {
            distributedLock.unlockAutoRenewal(key, value);
        }
    }
}
