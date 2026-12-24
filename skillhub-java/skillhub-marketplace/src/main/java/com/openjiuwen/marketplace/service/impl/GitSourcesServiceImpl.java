package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.marketplace.entity.GitSources;
import com.openjiuwen.marketplace.mapper.GitSourcesMapper;
import com.openjiuwen.marketplace.service.GitSourcesService;
import org.springframework.stereotype.Service;

/**
 * Git 源；凭据加密引用存储，不同步二进制内容 服务实现。
 */
@Service
public class GitSourcesServiceImpl extends ServiceImpl<GitSourcesMapper, GitSources> implements GitSourcesService {
}
