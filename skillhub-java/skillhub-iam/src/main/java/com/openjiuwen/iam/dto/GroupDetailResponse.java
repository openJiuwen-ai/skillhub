package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 群组创建/详情响应。
 *
 * <p>群组计数均来自成员、授权、密钥、审批表的实时聚合；{@code viewerRole} 表示当前用户与群组的真实关系
 * （owner / member），系统管理员未加入群组时为 null；{@code viewerCanManage} 为资源级管理权限判定结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupDetailResponse {

    /** 群组 ID */
    private String groupId;

    /** 群组名称 */
    private String name;

    /** 群组描述 */
    private String description;

    /** 群主用户 ID */
    private String ownerId;

    /** 群主显示名 */
    private String ownerName;

    /** 群组分类：app / agent / user */
    private String groupType;

    /** 成员数量 */
    private long memberCount;

    /** 授权记录数量 */
    private long grantCount;

    /** 访问密钥数量 */
    private long keyCount;

    /** 审批记录总数 */
    private long approvalCount;

    /** 待审批记录数量 */
    private long pendingApprovalCount;

    /** 当前用户真实群组关系：owner / member；非成员为 null */
    private String viewerRole;

    /** 当前用户是否可管理该群组 */
    private boolean viewerCanManage;

    /** 创建时间（北京时间） */
    private LocalDateTime createTime;

    /** 更新时间（北京时间） */
    private LocalDateTime updateTime;
}
