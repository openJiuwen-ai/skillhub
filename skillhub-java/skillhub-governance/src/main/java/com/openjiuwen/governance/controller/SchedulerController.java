package com.openjiuwen.governance.controller;

import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.result.Result;
import com.openjiuwen.common.scheduler.SchedulerTaskExecutor;
import com.openjiuwen.common.scheduler.SchedulerTaskStatus;
import com.openjiuwen.common.security.RequirePermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端定时任务状态查询接口。
 *
 * <p>返回当前实例已登记定时任务的最近一次执行状态，供系统管理页面展示；没有本机执行记录时
 * 状态为 {@code never}。多实例部署时各实例分别记录本地执行情况。
 */
@RestController
@RequestMapping("/admin/scheduler")
public class SchedulerController {

    private final SchedulerTaskExecutor schedulerTaskExecutor;

    /**
     * 构造定时任务状态 Controller。
     *
     * @param schedulerTaskExecutor 定时任务执行器
     */
    public SchedulerController(SchedulerTaskExecutor schedulerTaskExecutor) {
        this.schedulerTaskExecutor = schedulerTaskExecutor;
    }

    /**
     * 查询定时任务状态列表。
     *
     * @return 任务状态列表
     */
    @RequirePermission(RolePermissions.SYSTEM_CONFIG)
    @GetMapping("/tasks")
    public Result<List<SchedulerTaskStatus>> tasks() {
        return Result.success(schedulerTaskExecutor.listStatuses());
    }
}
