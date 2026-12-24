package com.openjiuwen.marketplace.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.marketplace.entity.MarketReviewFlows;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 审核模板步骤；同一 flow_id 按 sort_no 串行调用外部扫描；block_on_fail=1 失败则阻塞且不可强制通过；最后人工确认 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/MarketReviewFlowsMapper.xml 中。
 */
@Mapper
public interface MarketReviewFlowsMapper extends BaseMapper<MarketReviewFlows> {

    /**
     * 按流程维度分页查询审核流程；同一 flow_id 的多行节点聚合为一条流程记录。
     *
     * @param page     分页参数
     * @param flowName 流程名称模糊搜索关键字，可为空
     * @param enabled  流程整体启用状态（存在启用节点为 1），可为空
     * @return 流程分页结果，仅包含 flow_id、flow_name、create_time
     */
    IPage<MarketReviewFlows> selectFlowPage(Page<MarketReviewFlows> page,
                                            @Param("flowName") String flowName,
                                            @Param("enabled") Integer enabled);
}
