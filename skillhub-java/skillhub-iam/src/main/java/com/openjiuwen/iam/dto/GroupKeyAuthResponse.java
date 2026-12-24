package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 群组访问密钥鉴权响应。
 *
 * <p>返回当前群组访问密钥可访问的授权范围：只包含本群组已授权、且当前仍可访问的
 * 资产/版本。{@code versionId} 为空表示该资产的全部已过审可用版本。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupKeyAuthResponse {

    /** 密钥鉴权是否成功；成功返回 200 时恒为 true */
    private boolean authenticated;

    /** 密钥所属群组 ID */
    private String groupId;

    /** 密钥所属群组名称 */
    private String groupName;

    /** 当前密钥可访问的资产/版本授权范围 */
    private List<GroupKeyGrantScopeResponse> grants;
}
