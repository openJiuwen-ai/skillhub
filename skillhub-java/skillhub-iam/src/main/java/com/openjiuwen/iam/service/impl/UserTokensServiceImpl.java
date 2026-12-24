package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.iam.entity.UserTokens;
import com.openjiuwen.iam.mapper.UserTokensMapper;
import com.openjiuwen.iam.service.UserTokensService;
import org.springframework.stereotype.Service;

/**
 * 登录令牌；一次登录一行，明文 token 唯一；请求刷新 last_active_at；空闲超过 7 天由定时任务删行；登出/踢人直接删行；厂商 access_token 用完即弃、不落库 服务实现。
 */
@Service
public class UserTokensServiceImpl extends ServiceImpl<UserTokensMapper, UserTokens> implements UserTokensService {
}
