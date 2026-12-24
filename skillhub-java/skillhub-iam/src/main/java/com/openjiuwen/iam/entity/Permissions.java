package com.openjiuwen.iam.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 角色字典；只描述角色，不存权限码与模块；权限矩阵写在代码枚举 RolePermissions 中
 * <p>对应表：permissions</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("permissions")
public class Permissions implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 角色 ID，ULID（时间有序字符串） */
    @TableId(value = "permission_id", type = IdType.ASSIGN_ID)
    private String permissionId;

    /** 角色编码：USER / REVIEWER / SYSTEM_ADMIN，鉴权唯一输入 */
    @TableField("role_code")
    private String roleCode;

    /** 角色名称，前端展示用，如 普通用户 / 审核员 / 系统管理员 */
    @TableField("role_name")
    private String roleName;

    /** 角色说明 */
    @TableField("description")
    private String description;

    /** 创建时间（北京时间） */
    @TableField("create_time")
    private LocalDateTime createTime;

}
