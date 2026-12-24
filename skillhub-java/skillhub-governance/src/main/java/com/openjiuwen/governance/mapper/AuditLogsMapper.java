package com.openjiuwen.governance.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.governance.entity.AuditLogs;
import org.apache.ibatis.annotations.Mapper;

/**
 * 审计日志：字段与前端列表“时间、操作对象（显示名+包名）、对象类型、版本、操作类型、状态、操作人、来源、耗时、操作时间”一一对应；不可更新删除 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/AuditLogsMapper.xml 中。
 */
@Mapper
public interface AuditLogsMapper extends BaseMapper<AuditLogs> {
}
