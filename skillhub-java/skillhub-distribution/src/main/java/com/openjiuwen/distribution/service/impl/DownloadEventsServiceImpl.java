package com.openjiuwen.distribution.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.openjiuwen.common.enums.DownloadSource;
import com.openjiuwen.common.result.PageResult;
import com.openjiuwen.distribution.download.DownloadEventItem;
import com.openjiuwen.distribution.download.DownloadEventQuery;
import com.openjiuwen.distribution.entity.DownloadEvents;
import com.openjiuwen.distribution.mapper.DownloadEventsMapper;
import com.openjiuwen.distribution.service.DownloadEventsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * 下载流水；保留 13 个月，用于统计与对账 服务实现。
 */
@Service
public class DownloadEventsServiceImpl extends ServiceImpl<DownloadEventsMapper, DownloadEvents> implements DownloadEventsService {
    /** COUNT和当前页读取共用只读事务，直接查询流水表，不连接资产表或排除历史资产。 */
    @Override
    @Transactional(readOnly = true)
    public PageResult<DownloadEventItem> queryPage(DownloadEventQuery query) {
        Objects.requireNonNull(query, "下载流水分页参数不能为空");
        query.validatePagination();
        long pageNum = query.normalizedPageNum();
        long pageSize = query.normalizedPageSize();

        // 查询即限定返回字段；相同时间以流水ID倒序稳定排序，不去重同用户重复下载。
        var wrapper = Wrappers.<DownloadEvents>lambdaQuery()
                .select(DownloadEvents::getDownloadEventId, DownloadEvents::getAssetId,
                        DownloadEvents::getVersionId, DownloadEvents::getSource, DownloadEvents::getCreateTime)
                .orderByDesc(DownloadEvents::getCreateTime, DownloadEvents::getDownloadEventId);
        var page = baseMapper.selectPage(new Page<DownloadEvents>(pageNum, pageSize), wrapper);
        var records = page.getRecords().stream().map(event -> new DownloadEventItem(event.getDownloadEventId(),
                event.getAssetId(), event.getVersionId(), DownloadSource.fromCode(event.getSource()),
                event.getCreateTime())).toList();
        // 超出末页仍保留插件COUNT所得的全表总数，不能使用当前页条数代替。
        return PageResult.of(records, page.getTotal(), pageNum, pageSize);
    }
}
