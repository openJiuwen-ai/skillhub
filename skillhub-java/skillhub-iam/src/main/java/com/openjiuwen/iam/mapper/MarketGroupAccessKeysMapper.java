package com.openjiuwen.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.iam.entity.MarketGroupAccessKeys;
import org.apache.ibatis.annotations.Mapper;

/**
 * 群组访问密钥，群组级、不绑定成员；存完整明文、展示脱敏；删除即失效，无过期 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketGroupAccessKeysMapper.xml 中。
 */
@Mapper
public interface MarketGroupAccessKeysMapper extends BaseMapper<MarketGroupAccessKeys> {
}
