package com.openjiuwen.distribution.search.index;

import com.openjiuwen.common.error.*;
import com.openjiuwen.common.redis.RedisKeyConstants;
import net.javacrumbs.shedlock.core.*;
import net.javacrumbs.shedlock.provider.redis.spring.RedisLockProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.stereotype.Component;
import java.time.*;

/** HTTP重建和事件补偿共用ShedLock；批次间续租，失去锁后停止写入，不等待其他构建。 */
@Component
@ConditionalOnProperty(name = {"skillhub.search.enabled", "skillhub.storage.enabled"}, havingValue = "true")
public class IndexBuildLock {
    private static final Duration LEASE = Duration.ofMinutes(10);
    private final LockProvider provider;
    /** 使用已有Redis连接工厂及公共完整锁前缀，保留ShedLock原有键值规则，不创建锁表。 */
    @Autowired public IndexBuildLock(RedisConnectionFactory connections) {
        this(new RedisLockProvider(connections, "asset-index", RedisKeyConstants.LOCK_SEARCH_INDEX));
    }
    /** 测试替身不访问Redis。 */
    IndexBuildLock(LockProvider provider) { this.provider = provider; }
    /** 冲突明确返回409；Redis不可用时不能绕过分布式锁继续构建。 */
    public Lease acquire() {
        try {
            Instant requestedAt = Instant.now();
            return new Lease(provider.lock(new LockConfiguration(requestedAt, "build", LEASE, Duration.ZERO))
                    .orElseThrow(() -> new BizException(CommonErrorCode.CONFLICT, "已有索引构建正在运行")), requestedAt.plus(LEASE));
        } catch (BizException ex) { throw ex; }
        catch (RuntimeException ex) { throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "索引构建锁不可用"); }
    }
    /** 每个有界源批次、远程写入及快照发布前检查并续租。 */
    public static final class Lease implements AutoCloseable {
        private SimpleLock lock;
        private Instant deadline;
        private Lease(SimpleLock lock, Instant deadline) { this.lock = lock; this.deadline = deadline; }
        /** 过期不再续租冒充持有者；扩展失败中止，本次未发布快照由重试补偿。 */
        public void check() {
            if (!Instant.now().isBefore(deadline)) throw new BizException(CommonErrorCode.CONFLICT, "索引构建锁已过期，请重试");
            try {
                Instant requestedAt = Instant.now();
                lock = lock.extend(LEASE, Duration.ZERO).orElseThrow(() -> new BizException(CommonErrorCode.CONFLICT, "索引构建锁已失效"));
                // 从请求前计时，不能把Redis往返耗时错误计入剩余有效租期。
                deadline = requestedAt.plus(LEASE);
            } catch (BizException ex) { throw ex; }
            catch (RuntimeException ex) { throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "索引构建锁续租失败"); }
        }
        /** 释放ShedLock拥有的锁，异常不触发无锁重建。 */
        @Override public void close() { lock.unlock(); }
    }
}
