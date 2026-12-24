package com.openjiuwen.iam.oauth;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * OAuth 一次性 state 记录。
 *
 * <p>由授权跳转接口写入 Redis，回调接口通过 {@link OAuthStateStore#consume} 原子读取并删除，
 * 保证同一个 state 只能完成一次登录。记录中只保存回调时需要的回跳目标，不保存客户端密钥等敏感信息。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuthStateRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 发起授权的厂商编码，回调时校验与路径中的 provider 一致 */
    private String provider;

    /** 经白名单校验的本地回环回跳地址；为空表示回调后跳转默认前端 /login */
    private String redirectTo;
}
