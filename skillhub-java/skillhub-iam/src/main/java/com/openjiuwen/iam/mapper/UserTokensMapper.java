package com.openjiuwen.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.iam.entity.UserTokens;
import org.apache.ibatis.annotations.Mapper;

/**
 * 登录令牌；一次登录一行，明文 token 唯一；请求刷新 last_active_at；空闲超过 7 天由定时任务删行；登出/踢人直接删行；厂商 access_token 用完即弃、不落库 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/UserTokensMapper.xml 中。
 */
@Mapper
public interface UserTokensMapper extends BaseMapper<UserTokens> {
}
