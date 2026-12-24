package com.openjiuwen.governance.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.governance.entity.AuditLogs;
import com.openjiuwen.governance.mapper.AuditLogsMapper;
import com.openjiuwen.governance.service.AuditLogsService;
import org.springframework.stereotype.Service;

/**
 * 审计日志：字段与前端列表“时间、操作对象（显示名+包名）、对象类型、版本、操作类型、状态、操作人、来源、耗时、操作时间”一一对应；不可更新删除 服务实现。
 */
@Service
public class AuditLogsServiceImpl extends ServiceImpl<AuditLogsMapper, AuditLogs> implements AuditLogsService {
}
