package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.GitSources;
import org.apache.ibatis.annotations.Mapper;

/**
 * Git 源；凭据加密引用存储，不同步二进制内容 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/GitSourcesMapper.xml 中。
 */
@Mapper
public interface GitSourcesMapper extends BaseMapper<GitSources> {
}
