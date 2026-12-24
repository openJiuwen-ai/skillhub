package com.openjiuwen.iam.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.openjiuwen.iam.entity.Permissions;
import com.openjiuwen.iam.mapper.PermissionsMapper;
import com.openjiuwen.iam.service.PermissionsService;
import org.springframework.stereotype.Service;

/**
 * 角色字典；只描述角色，不存权限码与模块；权限矩阵写在代码枚举 RolePermissions 中 服务实现。
 */
@Service
public class PermissionsServiceImpl extends ServiceImpl<PermissionsMapper, Permissions> implements PermissionsService {
}
