package com.openjiuwen.marketplace.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.common.data.entity.MarketCategories;
import com.openjiuwen.common.data.mapper.MarketCategoriesMapper;
import com.openjiuwen.common.data.service.MarketCategoriesService;
import org.springframework.stereotype.Service;

/**
 * 分类/标签记录：dimension 有值=分类字典行，为空=标签记录行；不建父子层级；sort 仅分类维度内排序用 服务实现。
 */
@Service
public class MarketCategoriesServiceImpl extends ServiceImpl<MarketCategoriesMapper, MarketCategories> implements MarketCategoriesService {
}
