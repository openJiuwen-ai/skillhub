package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 群组列表项响应。
 *
 * <p>包含群组基础信息、群主、成员数与授权数概要，以及当前用户在群组中的真实关系和是否可管理。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupListItemResponse {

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

    /** 当前用户真实群组关系：owner / member；非成员（如系统管理员）为 null */
    private String viewerRole;

    /** 当前用户是否可管理该群组 */
    private boolean viewerCanManage;

    /** 创建时间（北京时间） */
    private LocalDateTime createTime;

    /** 更新时间（北京时间） */
    private LocalDateTime updateTime;
}
