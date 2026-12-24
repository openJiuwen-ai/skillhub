package com.openjiuwen.iam.access;

import com.openjiuwen.common.data.service.UsersService;
import com.openjiuwen.common.enums.*;
import com.openjiuwen.common.error.*;
import com.openjiuwen.common.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 系统权限只采用当前用户的数据库角色，不接受HTTP参数或群组密钥充当管理员。 */
@Service
@RequiredArgsConstructor
public class SystemPermissionService implements SystemPermissionEvaluator {
    private final UsersService users;

    /** 按现有权限矩阵判断，停用和角色变更立即生效。 */
    @Override public void require(ArtifactPrincipal principal, RolePermissions permission) {
        if (principal == null || principal.userId() == null) throw new BizException(CommonErrorCode.UNAUTHORIZED);
        if (principal.groupId() != null || principal.consumerType() != ConsumerType.USER) throw new BizException(CommonErrorCode.FORBIDDEN);
        var user = users.getById(principal.userId());
        if (user == null || !UserStatus.ACTIVE.getCode().equals(user.getStatus())
                || !StringCodeEnums.isValidCode(UserRole.class, user.getRoleCode())) throw new BizException(CommonErrorCode.UNAUTHORIZED);
        if (!permission.isGranted(UserRole.fromCode(user.getRoleCode()))) throw new BizException(CommonErrorCode.FORBIDDEN);
    }
}
