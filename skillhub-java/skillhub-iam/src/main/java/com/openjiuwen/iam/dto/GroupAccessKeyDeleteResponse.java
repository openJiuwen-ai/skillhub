package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 群组访问密钥删除响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupAccessKeyDeleteResponse {

    /** 群组 ID */
    private String groupId;

    /** 已删除（或不存在而幂等成功）的访问密钥记录 ID */
    private String accessKeyId;
}
