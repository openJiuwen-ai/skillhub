package com.openjiuwen.common.log;

/**
 * 敏感字段脱敏类型。
 */
public enum MaskType {

    /** 手机号：保留前 3 后 4 */
    PHONE,

    /** 邮箱：保留首字符与域名 */
    EMAIL,

    /** 身份证号：保留前 6 后 4 */
    ID_CARD,

    /** 姓名：保留首字 */
    NAME,

    /** 密钥 / 令牌 / 密码：短值全部打码，长值保留前 4 后 4 */
    SECRET
}
