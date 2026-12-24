package com.openjiuwen.common.enums;

/**
 * 对外以字符串编码的枚举契约。
 *
 * <p>所有公共状态 / 类型 / 角色枚举实现本接口：
 * 数据库、Redis、接口请求与响应统一使用 {@link #getCode()} 对应的字符串编码，
 * 禁止依赖枚举序号或 Java 枚举名对外传输。
 */
public interface StringCodeEnum {

    /** 对外与持久化使用的字符串编码 */
    String getCode();

    /** 中文展示名 */
    String getLabel();
}
