package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 管理端用户分页查询列表项。
 *
 * <p>返回用户主数据、角色与启停状态，供用户管理页面展示；不返回登录令牌等敏感字段。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminUserResponse {

    /** 站内用户 ID */
    private String userId;

    /** 登录来源：gitcode / github / agentos */
    private String provider;

    /** 第三方平台内的用户唯一标识 */
    private String providerUserId;

    /** 第三方平台登录名 */
    private String login;

    /** 显示名 */
    private String name;

    /** 邮箱，可为空 */
    private String email;

    /** 角色编码：USER / REVIEWER / SYSTEM_ADMIN */
    private String role;

    /** 账号状态：active / disabled */
    private String status;

    /** 最近登录时间 */
    private LocalDateTime lastLoginAt;

    /** 最近登录 IP（仅管理端可见） */
    private String lastLoginIp;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
