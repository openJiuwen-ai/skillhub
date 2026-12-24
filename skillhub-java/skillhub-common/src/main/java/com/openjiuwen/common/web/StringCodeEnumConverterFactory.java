package com.openjiuwen.common.web;

import com.openjiuwen.common.enums.StringCodeEnum;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.convert.converter.ConverterFactory;
import org.springframework.lang.NonNull;

/**
 * Spring MVC 请求参数转换：把字符串编码转换为实现 {@link StringCodeEnum} 的枚举。
 */
public class StringCodeEnumConverterFactory implements ConverterFactory<String, StringCodeEnum> {

    /**
     * 获取指定枚举类型的字符串编码转换器。
     *
     * @param targetType 目标枚举类型
     * @param <T>        枚举类型
     * @return 字符串到枚举的转换器
     */
    @Override
    @NonNull
    public <T extends StringCodeEnum> Converter<String, T> getConverter(@NonNull Class<T> targetType) {
        return source -> {
            String code = source.trim();
            if (code.isEmpty()) {
                return null;
            }
            for (T constant : targetType.getEnumConstants()) {
                if (constant.getCode().equals(code)) {
                    return constant;
                }
            }
            throw new IllegalArgumentException("未知的 " + targetType.getSimpleName() + " 编码: " + code);
        };
    }
}
