package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 群组删除响应。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupDeleteResponse {

    /** 已删除的群组 ID */
    private String groupId;
}
