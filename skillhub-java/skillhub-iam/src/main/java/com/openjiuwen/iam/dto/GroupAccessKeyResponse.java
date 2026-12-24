package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 群组访问密钥列表项。
 *
 * <p>列表只返回脱敏后的密钥值（前 8 后 4），完整明文仅在生成密钥时返回一次；
 * 密钥为群组级、不绑定成员，因此不包含成员字段。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupAccessKeyResponse {

    /** 访问密钥记录 ID */
    private String accessKeyId;

    /** 脱敏后的密钥值，格式：前 8 位 + 8 个圆点 + 后 4 位 */
    private String keyValue;

    /** 密钥名称 */
    private String name;

    /** 创建人用户 ID */
    private String createdBy;

    /** 创建人显示名；用户不存在时回退用户 ID */
    private String createdByName;

    /** 最近使用时间（北京时间）；从未使用为 null */
    private LocalDateTime lastUsedAt;

    /** 创建时间（北京时间） */
    private LocalDateTime createTime;
}
