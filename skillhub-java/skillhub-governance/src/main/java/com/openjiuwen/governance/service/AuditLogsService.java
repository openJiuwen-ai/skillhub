package com.openjiuwen.governance.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.governance.entity.AuditLogs;

/**
 * 审计日志：字段与前端列表“时间、操作对象（显示名+包名）、对象类型、版本、操作类型、状态、操作人、来源、耗时、操作时间”一一对应；不可更新删除 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.governance.service.impl。
 */
public interface AuditLogsService extends IService<AuditLogs> {
}
