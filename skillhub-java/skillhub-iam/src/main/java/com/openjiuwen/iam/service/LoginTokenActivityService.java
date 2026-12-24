package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.openjiuwen.iam.entity.UserTokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 登录令牌最近活跃时间异步刷新。
 *
 * <p>按设计约束“同一令牌 5 分钟内最多刷新一次”：调用方先用令牌行中的 last_active_at 判断是否需要刷新，
 * 异步执行时再通过条件更新（last_active_at 为空或早于阈值）兜底，避免并发请求重复写入。
 */
@Component
public class LoginTokenActivityService {

    private static final Logger log = LoggerFactory.getLogger(LoginTokenActivityService.class);

    private final UserTokensService userTokensService;

    /**
     * 构造令牌活跃时间服务。
     *
     * @param userTokensService 登录令牌表级服务
     */
    public LoginTokenActivityService(UserTokensService userTokensService) {
        this.userTokensService = userTokensService;
    }

    /**
     * 异步刷新令牌最近活跃时间。
     *
     * @param tokenId  令牌 ID
     * @param activeAt 本次请求时间
     * @param cutoff   刷新阈值（activeAt 前 5 分钟），仅 last_active_at 为空或早于等于该时间时才更新
     */
    @Async("applicationTaskExecutor")
    public void refreshLastActive(String tokenId, LocalDateTime activeAt, LocalDateTime cutoff) {
        try {
            // 使用列名更新，条件更新仅更新 last_active_at，避免覆盖并发请求刷新的更新值
            UpdateWrapper<UserTokens> wrapper = new UpdateWrapper<UserTokens>()
                    .eq("token_id", tokenId)
                    .and(condition -> condition.isNull("last_active_at")
                            .or()
                            .le("last_active_at", cutoff))
                    .set("last_active_at", activeAt);
            userTokensService.update(wrapper);
        } catch (Exception ex) {
            // 活跃时间刷新失败不影响主请求；不输出令牌值
            log.warn("异步刷新登录令牌最近活跃时间失败 tokenId={}, exception={}", tokenId,
                    ex.getClass().getName());
        }
    }
}
