package com.openjiuwen.iam.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 群组访问密钥创建请求。
 */
@Data
public class GroupAccessKeyCreateRequest {

    /** 群组 ID，不能为空 */
    @NotBlank(message = "groupId 不能为空")
    @Size(max = 50, message = "groupId 长度不能超过 50")
    @JsonAlias("group_id")
    private String groupId;

    /** 密钥名称；空白时使用默认名称“群组密钥” */
    @Size(max = 128, message = "密钥名称长度不能超过 128")
    private String name;
}
