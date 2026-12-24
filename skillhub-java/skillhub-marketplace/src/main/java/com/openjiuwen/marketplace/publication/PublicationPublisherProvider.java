package com.openjiuwen.marketplace.publication;

import com.openjiuwen.common.error.*;
import com.openjiuwen.common.enums.RolePermissions;
import com.openjiuwen.common.security.ArtifactPrincipal;
import com.openjiuwen.common.security.SystemPermissionEvaluator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 上传发布与草稿的归属接入点：使用可信用户身份并复用统一发布权限。 */
@Component
@RequiredArgsConstructor
public class PublicationPublisherProvider {
    /** 角色及账号状态由auth归属模块回表校验，不在资产模块复制权限矩阵。 */
    private final SystemPermissionEvaluator permissions;

    /** 校验真实用户的asset.publish权限并返回其ID，不能使用群组密钥创建者作为发布者。 */
    public String publisherId(ArtifactPrincipal principal) {
        if (principal == null || principal.userId() == null) {
            throw new BizException(principal != null && principal.groupId() != null
                    ? CommonErrorCode.FORBIDDEN : CommonErrorCode.UNAUTHORIZED);
        }
        permissions.require(principal, RolePermissions.ASSET_PUBLISH);
        return principal.userId();
    }

}
