package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 群组访问密钥可访问的授权范围项。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupKeyGrantScopeResponse {

    /** 资产 ID */
    private String assetId;

    /** 版本 ID；为空表示该资产的全部已过审可用版本 */
    private String versionId;
}
