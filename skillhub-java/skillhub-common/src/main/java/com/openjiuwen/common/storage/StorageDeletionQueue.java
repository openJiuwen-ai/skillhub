package com.openjiuwen.common.storage;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.redis.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

/** Redis延迟对象清理技术队列。任务和保护期先登记再提交业务事务；执行器必须回表确认无引用。 */
@Component
@RequiredArgsConstructor
public class StorageDeletionQueue {
    /** 删除受理后至少保留对象七天，不等同于自动恢复业务数据。 */
    public static final Duration RETENTION = Duration.ofDays(7);
    /** 队列及保护键保留30天；Redis数据丢失时由孤儿扫描重新观察并重新等待七天。 */
    private static final Duration TTL = RedisTtl.THIRTY_DAYS;
    private static final String PENDING = RedisKeyConstants.STORAGE_DELETIONS;
    private final RedisClient redis;
    private final ObjectMapper json;

    /**
     * 登记经业务确认的实际ZIP路径，Redis失败应让调用方回滚数据库删除。
     * @param packageKey 数据库记录的ZIP对象路径，不接受HTTP传入
     * @param acceptedAt 删除受理时间
     * @return 最早物理清理时间
     */
    public Instant enqueue(String packageKey, Instant acceptedAt) {
        requirePackage(packageKey);
        try {
            long deadline = redis.extendDeadline(holdKey(packageKey), acceptedAt.plus(RETENTION).toEpochMilli(), TTL);
            var ticket = new Ticket(UUID.randomUUID().toString(), packageKey, deadline);
            redis.schedule(PENDING, encode(ticket), deadline, TTL);
            return Instant.ofEpochMilli(deadline);
        } catch (RuntimeException failure) {
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE, "对象清理任务登记失败，请稍后重试");
        }
    }

    /** 孤儿首次发现时开启独立七天保护，禁止将对象创建时间误当作业务删除时间。 */
    public void observeOrphan(String packageKey, Instant observedAt) {
        requirePackage(packageKey);
        String hold = holdKey(packageKey);
        redis.setIfAbsent(hold, Long.toString(observedAt.plus(RETENTION).toEpochMilli()), TTL);
        String value = redis.get(hold);
        if (value == null) throw new IllegalStateException("孤儿对象保护期未确认");
        long deadline = Long.parseLong(value);
        var ticket = new Ticket("orphan-" + digest(packageKey), packageKey, deadline);
        redis.schedule(PENDING, encode(ticket), Math.max(deadline, observedAt.toEpochMilli()), TTL);
    }

    /** 有界读取到期任务，调用者以对象路径租约互斥，清理成功后确认原member。 */
    public Set<String> due(Instant now) { return redis.due(PENDING, now.toEpochMilli(), 50); }

    /** 从内部JSON恢复任务，同时严格限制可删除对象为标准ZIP及其配套图标。 */
    public Ticket decode(String member) {
        try {
            var ticket = json.readValue(member, Ticket.class); requirePackage(ticket.packageKey());
            if (ticket.id() == null || ticket.id().isBlank() || ticket.notBefore() < 0) throw new IllegalArgumentException("清理任务不合法");
            return ticket;
        } catch (JsonProcessingException ex) { throw new IllegalArgumentException("清理任务无法解析", ex); }
    }

    /** 重试或延长保护只调整同一任务的score，不生成可能误确认的新任务。 */
    public void retry(String member, Instant dueAt) { redis.schedule(PENDING, member, dueAt.toEpochMilli(), TTL); }

    /** 按原任务member确认，不影响其他请求新登记的清理任务。 */
    public void acknowledge(String member) { redis.acknowledge(PENDING, member); }

    /** 同一路径的后续删除可延长保护期，旧任务执行前必须再次读取。 */
    public long retainedUntil(Ticket ticket) {
        String value = redis.get(holdKey(ticket.packageKey()));
        return Math.max(ticket.notBefore(), value == null ? 0 : Long.parseLong(value));
    }

    /** 每个实际ZIP及图标共用五分钟租约，覆盖现有单次存储调用超时。 */
    public boolean acquire(Ticket ticket, String owner) {
        return redis.setIfAbsent(lockKey(ticket.packageKey()), owner, Duration.ofMinutes(5));
    }

    /** 条件释放租约，避免误释放其他节点。 */
    public void release(Ticket ticket, String owner) { redis.deleteIfValue(lockKey(ticket.packageKey()), owner); }

    /** 限制队列只管理资产ZIP，不允许删除索引、导出或其他业务对象。 */
    private void requirePackage(String key) {
        if (!StorageKeyBuilder.isArtifactKey(key) || !key.endsWith("/package.zip")) throw new BizException(CommonErrorCode.PARAM_INVALID, "版本对象路径不合法");
    }

    /** 序列化只包含路径和时间，不包含文件正文或访问凭据。 */
    private String encode(Ticket ticket) {
        try { return json.writeValueAsString(ticket); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("清理任务序列化失败", ex); }
    }

    /** 路径摘要作为合法Redis键段，不在键中嵌入斜线或存储路径。 */
    private String holdKey(String key) { return RedisKeyConstants.STORAGE_HOLD_PREFIX + digest(key); }
    /** 对象路径级互斥键。 */
    private String lockKey(String key) { return RedisKeyConstants.LOCK_STORAGE_DELETE_PREFIX + digest(key); }
    /** 使用JDK摘要工具稳定生成键，不重复实现摘要算法。 */
    private String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    /** 唯一任务标识、实际ZIP和最早清理时间；不代表数据库一定已经提交删除。 */
    public record Ticket(String id, String packageKey, long notBefore) { }
}
