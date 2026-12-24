package com.openjiuwen.iam.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 群组访问密钥创建响应。
 *
 * <p>{@code keyValue} 为完整明文，仅在创建成功时返回一次；后续列表接口只返回脱敏值。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupAccessKeyCreateResponse {

    /** 访问密钥记录 ID */
    private String accessKeyId;

    /** 完整密钥明文，如 skh_u_xxx；仅本次响应返回一次 */
    private String keyValue;

    /** 密钥名称 */
    private String name;

    /** 创建人用户 ID */
    private String createdBy;

    /** 创建人显示名；用户不存在时回退用户 ID */
    private String createdByName;

    /** 最近使用时间；新建密钥为 null */
    private LocalDateTime lastUsedAt;

    /** 创建时间（北京时间） */
    private LocalDateTime createTime;
}
