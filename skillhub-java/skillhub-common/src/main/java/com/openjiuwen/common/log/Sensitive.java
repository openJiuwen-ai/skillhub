package com.openjiuwen.common.log;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记日志输出时需要脱敏的字段，配合 {@link SensitiveLogMasker#toLogString(Object)} 使用。
 */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Sensitive {

    /** 脱敏类型，默认按密钥处理 */
    MaskType value() default MaskType.SECRET;
}
