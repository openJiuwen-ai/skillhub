package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.iam.entity.UserTokens;

/**
 * 登录令牌；一次登录一行，明文 token 唯一；请求刷新 last_active_at；空闲超过 7 天由定时任务删行；登出/踢人直接删行；厂商 access_token 用完即弃、不落库 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.iam.service.impl。
 */
public interface UserTokensService extends IService<UserTokens> {
}
