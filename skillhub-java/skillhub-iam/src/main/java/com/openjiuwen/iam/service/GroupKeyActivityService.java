package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.openjiuwen.iam.entity.MarketGroupAccessKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 群组访问密钥最近使用时间异步刷新。
 *
 * <p>群组密钥每次鉴权成功后异步更新 {@code last_used_at}；通过条件更新保证只把时间向前推进，
 * 并发请求不会互相覆盖。刷新失败只记录告警日志，不影响主请求，也不输出密钥明文。
 */
@Component
public class GroupKeyActivityService {

    private static final Logger log = LoggerFactory.getLogger(GroupKeyActivityService.class);

    private final MarketGroupAccessKeysService marketGroupAccessKeysService;

    /**
     * 构造群组访问密钥活跃时间服务。
     *
     * @param marketGroupAccessKeysService 群组访问密钥表级服务
     */
    public GroupKeyActivityService(MarketGroupAccessKeysService marketGroupAccessKeysService) {
        this.marketGroupAccessKeysService = marketGroupAccessKeysService;
    }

    /**
     * 异步刷新访问密钥最近使用时间。
     *
     * @param accessKeyId 访问密钥记录 ID
     * @param usedAt      本次使用时间
     */
    @Async("applicationTaskExecutor")
    public void refreshLastUsed(String accessKeyId, LocalDateTime usedAt) {
        if (!StringUtils.hasText(accessKeyId) || usedAt == null) {
            return;
        }
        try {
            UpdateWrapper<MarketGroupAccessKeys> wrapper = new UpdateWrapper<MarketGroupAccessKeys>()
                    .eq("access_key_id", accessKeyId)
                    .and(condition -> condition.isNull("last_used_at")
                            .or()
                            .lt("last_used_at", usedAt))
                    .set("last_used_at", usedAt);
            marketGroupAccessKeysService.update(wrapper);
        } catch (Exception ex) {
            // 活跃时间刷新失败不影响鉴权主流程；日志不输出密钥值
            log.warn("异步刷新群组访问密钥最近使用时间失败 accessKeyId={}, exception={}", accessKeyId,
                    ex.getClass().getName());
        }
    }
}
