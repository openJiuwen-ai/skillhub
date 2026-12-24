package com.openjiuwen.iam.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.openjiuwen.common.enums.GroupType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 群组创建请求。
 */
@Data
public class GroupCreateRequest {

    /** 群组名称，不能为空 */
    @NotBlank(message = "群组名称不能为空")
    @Size(max = 128, message = "群组名称长度不能超过 128")
    private String name;

    /** 群组描述，可为空 */
    @Size(max = 4096, message = "群组描述长度不能超过 4096")
    private String description;

    /** 群组分类：app / agent / user；未传时按 user 处理 */
    @NotNull(message = "groupType 不能为空")
    @JsonAlias("group_type")
    private GroupType groupType = GroupType.USER;
}
