package com.openjiuwen.iam.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 群组删除请求。
 *
 * <p>平台接口统一使用 POST + 请求体传参，本对象承载待删除的群组 ID。
 */
@Data
public class GroupDeleteRequest {

    /** 群组 ID，不能为空 */
    @NotBlank(message = "groupId 不能为空")
    @Size(max = 50, message = "groupId 长度不能超过 50")
    @JsonAlias("group_id")
    private String groupId;
}
