package com.openjiuwen.iam.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.openjiuwen.common.enums.GroupType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 群组编辑请求。
 *
 * <p>仅群主或系统管理员可调用；name、description、groupType 均可选，
 * 未传字段保持原值，description 传入空字符串表示清空描述。
 */
@Data
public class GroupUpdateRequest {

    /** 群组 ID，不能为空 */
    @NotBlank(message = "groupId 不能为空")
    @Size(max = 50, message = "groupId 长度不能超过 50")
    @JsonAlias("group_id")
    private String groupId;

    /** 群组名称；未传保持原值，传入时不能为空白 */
    @Size(max = 128, message = "群组名称长度不能超过 128")
    private String name;

    /** 群组描述；未传保持原值，传入空字符串表示清空 */
    @Size(max = 4096, message = "群组描述长度不能超过 4096")
    private String description;

    /** 群组分类：app / agent / user；未传保持原值 */
    @JsonAlias("group_type")
    private GroupType groupType;
}
