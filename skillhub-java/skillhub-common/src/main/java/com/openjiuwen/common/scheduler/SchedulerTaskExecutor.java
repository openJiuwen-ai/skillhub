package com.openjiuwen.common.scheduler;

import com.openjiuwen.common.constant.TimeConstants;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

/**
 * 定时任务执行器。
 *
 * <p>统一封装任务登记、ShedLock 分布式锁防并发和最近一次执行状态记录，供各模块的定时任务复用。
 * 锁通过 ShedLock 的 {@link LockProvider} 获取，锁名使用 {@code skillhub-scheduler-{taskId}}；
 * 调度触发仍由各模块的 Spring {@code @Scheduled} 负责。状态保存在进程内，反映当前实例最近一次执行情况。
 */
@Component
public class SchedulerTaskExecutor {

    private static final Logger log = LoggerFactory.getLogger(SchedulerTaskExecutor.class);

    /** 默认锁租期：避免任务异常退出后锁长期不释放 */
    private static final Duration DEFAULT_LOCK_AT_MOST_FOR = Duration.ofMinutes(10);

    /** 任务 ID 允许字符：避免调度锁名包含特殊字符 */
    private static final Pattern TASK_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final LockProvider lockProvider;

    private final ConcurrentMap<String, SchedulerTaskDefinition> definitions = new ConcurrentHashMap<>();

    private final ConcurrentMap<String, SchedulerTaskStatus> statuses = new ConcurrentHashMap<>();

    /**
     * 构造定时任务执行器。
     *
     * @param lockProvider ShedLock 锁提供者
     */
    public SchedulerTaskExecutor(LockProvider lockProvider) {
        this.lockProvider = lockProvider;
    }

    /**
     * 登记任务定义；应用启动时可调用，未执行前状态为 {@code never}。
     *
     * @param definition 任务定义
     */
    public void register(SchedulerTaskDefinition definition) {
        validateDefinition(definition);
        definitions.put(definition.getTaskId(), definition);
        statuses.computeIfAbsent(definition.getTaskId(), taskId -> SchedulerTaskStatus.builder()
                .taskId(taskId)
                .name(definition.getName())
                .cron(definition.getCron())
                .status(SchedulerTaskState.NEVER)
                .message("未执行")
                .build());
    }

    /**
     * 执行一次任务。
     *
     * @param definition 任务定义
     * @param task       任务逻辑
     * @return 是否实际执行并成功；未获取锁、执行失败返回 false
     */
    public boolean execute(SchedulerTaskDefinition definition, Runnable task) {
        if (task == null) {
            return false;
        }
        validateDefinition(definition);
        register(definition);
        String taskId = definition.getTaskId();
        Duration lockAtMostFor = definition.getLockAtMostFor() == null
                || definition.getLockAtMostFor().isZero()
                || definition.getLockAtMostFor().isNegative()
                ? DEFAULT_LOCK_AT_MOST_FOR : definition.getLockAtMostFor();
        LockConfiguration lockConfiguration = new LockConfiguration(Instant.now(),
                "skillhub-scheduler-" + taskId, lockAtMostFor, Duration.ZERO);
        Optional<SimpleLock> lock;
        try {
            lock = lockProvider.lock(lockConfiguration);
        } catch (RuntimeException ex) {
            recordSkipped(definition, "ShedLock 不可用: " + safeMessage(ex));
            log.error("定时任务 ShedLock 不可用，跳过本次执行 taskId={}", taskId, ex);
            return false;
        }
        if (lock == null || lock.isEmpty()) {
            recordSkipped(definition, "未获取到 ShedLock 分布式锁");
            log.info("定时任务未获取到 ShedLock 分布式锁，可能由其他实例执行 taskId={}", taskId);
            return false;
        }

        SimpleLock simpleLock = lock.get();
        recordRunning(definition);
        try {
            task.run();
            recordFinished(definition, SchedulerTaskState.SUCCESS, "执行成功");
            return true;
        } catch (Exception ex) {
            recordFinished(definition, SchedulerTaskState.FAILED, safeMessage(ex));
            log.error("定时任务执行失败 taskId={}", taskId, ex);
            return false;
        } finally {
            try {
                simpleLock.unlock();
            } catch (RuntimeException ex) {
                log.warn("释放定时任务锁失败 taskId={}，等待租期自动过期", taskId, ex);
            }
        }
    }

    /**
     * 查询所有已登记任务的最近一次执行状态。
     *
     * @return 按任务 ID 排序的状态列表
     */
    public List<SchedulerTaskStatus> listStatuses() {
        return statuses.values().stream()
                .sorted(Comparator.comparing(SchedulerTaskStatus::getTaskId))
                .toList();
    }

    /**
     * 查询指定任务最近一次执行状态。
     *
     * @param taskId 任务 ID
     * @return 任务状态；未登记或任务 ID 为空返回 null
     */
    public SchedulerTaskStatus getStatus(String taskId) {
        if (!StringUtils.hasText(taskId)) {
            return null;
        }
        return statuses.get(taskId);
    }

    /**
     * 校验任务定义。
     *
     * @param definition 任务定义
     */
    private void validateDefinition(SchedulerTaskDefinition definition) {
        if (definition == null) {
            throw new IllegalArgumentException("定时任务定义不能为空");
        }
        String taskId = definition.getTaskId();
        if (!StringUtils.hasText(taskId) || !TASK_ID_PATTERN.matcher(taskId).matches()) {
            throw new IllegalArgumentException("定时任务 ID 只能包含字母、数字、下划线和短横线，长度 1-64");
        }
    }

    /**
     * 记录任务开始。
     *
     * @param definition 任务定义
     */
    private void recordRunning(SchedulerTaskDefinition definition) {
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        statuses.put(definition.getTaskId(), baseStatus(definition)
                .status(SchedulerTaskState.RUNNING)
                .lastStartTime(now)
                .message("执行中")
                .build());
    }

    /**
     * 记录任务结束。
     *
     * @param definition 任务定义
     * @param state      结束状态
     * @param message    结果信息
     */
    private void recordFinished(SchedulerTaskDefinition definition, SchedulerTaskState state, String message) {
        String taskId = definition.getTaskId();
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        statuses.compute(taskId, (id, current) -> {
            LocalDateTime start = current != null && current.getLastStartTime() != null
                    ? current.getLastStartTime() : now;
            long durationMs = Math.max(0L, Duration.between(start, now).toMillis());
            SchedulerTaskStatus.SchedulerTaskStatusBuilder builder = current == null
                    ? baseStatus(definition)
                    : SchedulerTaskStatus.builder()
                            .taskId(current.getTaskId())
                            .name(current.getName())
                            .cron(current.getCron());
            return builder.status(state)
                    .lastStartTime(start)
                    .lastFinishTime(now)
                    .durationMs(durationMs)
                    .message(message)
                    .build();
        });
    }

    /**
     * 记录任务跳过。
     *
     * @param definition 任务定义
     * @param message    跳过原因
     */
    private void recordSkipped(SchedulerTaskDefinition definition, String message) {
        LocalDateTime now = LocalDateTime.now(TimeConstants.ZONE);
        statuses.compute(definition.getTaskId(), (taskId, current) -> {
            // 本实例已有同任务运行中时，保留运行中状态，避免重复触发把状态覆盖为 skipped
            if (current != null && current.getStatus() == SchedulerTaskState.RUNNING) {
                return current;
            }
            return baseStatus(definition)
                    .status(SchedulerTaskState.SKIPPED)
                    .lastStartTime(now)
                    .lastFinishTime(now)
                    .durationMs(0L)
                    .message(message)
                    .build();
        });
    }

    /**
     * 构造任务状态基础字段。
     *
     * @param definition 任务定义
     * @return 状态 Builder
     */
    private SchedulerTaskStatus.SchedulerTaskStatusBuilder baseStatus(SchedulerTaskDefinition definition) {
        return SchedulerTaskStatus.builder()
                .taskId(definition.getTaskId())
                .name(definition.getName())
                .cron(definition.getCron());
    }

    /**
     * 异常信息截断，避免状态字段过长。
     *
     * @param ex 异常
     * @return 安全消息
     */
    private String safeMessage(Exception ex) {
        String message = StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : ex.getClass().getSimpleName();
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}
