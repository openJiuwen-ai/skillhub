package com.openjiuwen.iam.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 群组访问密钥删除请求。
 */
@Data
public class GroupAccessKeyDeleteRequest {

    /** 群组 ID，不能为空 */
    @NotBlank(message = "groupId 不能为空")
    @Size(max = 50, message = "groupId 长度不能超过 50")
    @JsonAlias("group_id")
    private String groupId;

    /** 访问密钥记录 ID，不能为空；兼容 keyId、key_id、id 别名 */
    @NotBlank(message = "accessKeyId 不能为空")
    @Size(max = 50, message = "accessKeyId 长度不能超过 50")
    @JsonAlias({"keyId", "key_id", "id"})
    private String accessKeyId;
}
