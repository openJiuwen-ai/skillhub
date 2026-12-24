package com.openjiuwen.common.enums;

/**
 * 字符串编码枚举查找工具。
 */
public final class StringCodeEnums {

    /** 工具类禁止实例化。 */
    private StringCodeEnums() {
    }

    /**
     * 按编码查找枚举，未匹配时抛出 IllegalArgumentException。
     */
    public static <E extends Enum<E> & StringCodeEnum> E fromCode(Class<E> enumType, String code) {
        if (code == null) {
            return null;
        }
        E value = fromCodeOrNull(enumType, code);
        if (value == null) {
            throw new IllegalArgumentException("未知的 " + enumType.getSimpleName() + " 编码: " + code);
        }
        return value;
    }

    /**
     * 按编码查找枚举，未匹配或编码为空时返回 null。
     */
    public static <E extends Enum<E> & StringCodeEnum> E fromCodeOrNull(Class<E> enumType, String code) {
        if (code == null) {
            return null;
        }
        for (E constant : enumType.getEnumConstants()) {
            if (constant.getCode().equals(code)) {
                return constant;
            }
        }
        return null;
    }

    /**
     * 判断编码是否属于指定枚举。
     */
    public static <E extends Enum<E> & StringCodeEnum> boolean isValidCode(Class<E> enumType, String code) {
        return fromCodeOrNull(enumType, code) != null;
    }
}
