package com.openjiuwen.common.security;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 资源访问判定的资源引用。
 *
 * <p>只保存资源标识，具体资产/版本/群组状态由 {@link AccessEvaluator} 的实现读取并判定，
 * 避免各业务域自行编写一套访问规则。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AccessResource {

    /** 资源类型 */
    private AccessResourceType type;

    /** 资产 ID，资产/版本访问必填 */
    private String assetId;

    /** 版本 ID，资产级访问可为空；非空时必须是该资产下的版本 */
    private String versionId;

    /** 群组 ID，群组资源必填；GRANT 动作必须使用群组资源 */
    private String groupId;

    /**
     * 构造资产/版本资源引用。
     *
     * @param assetId   资产 ID
     * @param versionId 版本 ID，可为空
     * @return 资源引用
     */
    public static AccessResource asset(String assetId, String versionId) {
        return AccessResource.builder()
                .type(AccessResourceType.ASSET)
                .assetId(assetId)
                .versionId(versionId)
                .build();
    }

    /**
     * 构造群组资源引用。
     *
     * @param groupId 群组 ID
     * @return 资源引用
     */
    public static AccessResource group(String groupId) {
        return AccessResource.builder()
                .type(AccessResourceType.GROUP)
                .groupId(groupId)
                .build();
    }

    /**
     * 构造群组授权动作的资源引用。
     *
     * @param groupId   群组 ID
     * @param assetId   资产 ID
     * @param versionId 版本 ID，可为空表示全部版本
     * @return 资源引用
     */
    public static AccessResource groupGrant(String groupId, String assetId, String versionId) {
        return AccessResource.builder()
                .type(AccessResourceType.GROUP)
                .groupId(groupId)
                .assetId(assetId)
                .versionId(versionId)
                .build();
    }
}
