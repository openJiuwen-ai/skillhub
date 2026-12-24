package com.openjiuwen.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.openjiuwen.iam.entity.Permissions;
import org.apache.ibatis.annotations.Mapper;

/**
 * 角色字典；只描述角色，不存权限码与模块；权限矩阵写在代码枚举 RolePermissions 中 Mapper。
 * 复杂 SQL 统一写在 resources/mapper/PermissionsMapper.xml 中。
 */
@Mapper
public interface PermissionsMapper extends BaseMapper<Permissions> {
}
