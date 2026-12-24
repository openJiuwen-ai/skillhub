package com.openjiuwen.iam.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.openjiuwen.iam.entity.Permissions;

/**
 * 角色字典；只描述角色，不存权限码与模块；权限矩阵写在代码枚举 RolePermissions 中 表级服务接口（模块内表级服务接口）。
 * 具体实现位于 com.openjiuwen.iam.service.impl。
 */
public interface PermissionsService extends IService<Permissions> {
}
