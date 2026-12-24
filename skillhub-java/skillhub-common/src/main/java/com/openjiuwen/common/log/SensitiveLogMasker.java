package com.openjiuwen.common.log;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 对象日志脱敏工具：把对象转为日志字符串，并按字段名或 {@link Sensitive} 注解对敏感字段脱敏。
 *
 * <p>仅用于日志，不用于接口响应序列化；接口响应应使用独立的 VO 做字段裁剪或脱敏。
 */
public final class SensitiveLogMasker {

    /** 判断字段名是否敏感 */
    private static final Pattern SENSITIVE_FIELD_NAME = Pattern.compile(
            "(?i).*(password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key"
                    + "|secret[_-]?key|authorization|credential).*");

    /** 最大递归深度 */
    private static final int MAX_DEPTH = 3;

    /** 工具类禁止实例化。 */
    private SensitiveLogMasker() {
    }

    /**
     * 输出脱敏后的对象日志字符串。
     */
    public static String toLogString(Object value) {
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        return format(value, 0, visited);
    }

    /**
     * 递归格式化单个值并处理敏感字段与循环引用。
     *
     * @param value   待格式化值
     * @param depth   当前递归深度
     * @param visited 已访问对象集合（用于检测循环引用）
     * @return 脱敏后的字符串
     */
    private static String format(Object value, int depth, Set<Object> visited) {
        if (value == null) {
            return "null";
        }
        if (isScalar(value)) {
            return value instanceof CharSequence ? SensitiveMasker.maskText(value.toString()) : String.valueOf(value);
        }
        if (depth >= MAX_DEPTH) {
            return "...";
        }
        if (!visited.add(value)) {
            return "<cycle>";
        }
        try {
            if (value instanceof Map<?, ?> map) {
                return formatMap(map, depth, visited);
            }
            if (value instanceof Iterable<?> iterable) {
                return formatIterable(iterable, depth, visited);
            }
            if (value.getClass().isArray()) {
                return formatArray(value, depth, visited);
            }
            if (value.getClass().getName().startsWith("java.")) {
                return String.valueOf(value);
            }
            return formatBean(value, depth, visited);
        } finally {
            visited.remove(value);
        }
    }

    /**
     * 格式化 Map，敏感 key 的值按密钥类型脱敏。
     *
     * @param map     Map 对象
     * @param depth   当前递归深度
     * @param visited 已访问对象集合
     * @return 格式化结果
     */
    private static String formatMap(Map<?, ?> map, int depth, Set<Object> visited) {
        List<String> entries = new ArrayList<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object entryValue = entry.getValue();
            if (isSensitiveName(key)) {
                String masked = entryValue == null
                        ? null : SensitiveMasker.mask(MaskType.SECRET, String.valueOf(entryValue));
                entries.add(key + "=" + masked);
            } else {
                entries.add(key + "=" + format(entryValue, depth + 1, visited));
            }
        }
        return "{" + String.join(", ", entries) + "}";
    }

    /**
     * 格式化 Iterable 集合。
     *
     * @param iterable 集合对象
     * @param depth    当前递归深度
     * @param visited  已访问对象集合
     * @return 格式化结果
     */
    private static String formatIterable(Iterable<?> iterable, int depth, Set<Object> visited) {
        List<String> items = new ArrayList<>();
        for (Object item : iterable) {
            items.add(format(item, depth + 1, visited));
        }
        return "[" + String.join(", ", items) + "]";
    }

    /**
     * 格式化数组对象。
     *
     * @param array   数组对象
     * @param depth   当前递归深度
     * @param visited 已访问对象集合
     * @return 格式化结果
     */
    private static String formatArray(Object array, int depth, Set<Object> visited) {
        int length = Array.getLength(array);
        List<String> items = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            items.add(format(Array.get(array, i), depth + 1, visited));
        }
        return "[" + String.join(", ", items) + "]";
    }

    /**
     * 格式化 Java Bean，按字段名或 {@link Sensitive} 注解脱敏。
     *
     * @param value   Bean 对象
     * @param depth   当前递归深度
     * @param visited 已访问对象集合
     * @return 格式化结果
     */
    private static String formatBean(Object value, int depth, Set<Object> visited) {
        List<String> parts = new ArrayList<>();
        Class<?> type = value.getClass();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers) || field.isSynthetic()) {
                    continue;
                }
                Object fieldValue = readField(field, value);
                Sensitive sensitive = field.getAnnotation(Sensitive.class);
                String fieldName = field.getName();
                if (sensitive != null) {
                    parts.add(fieldName + "=" + maskSensitive(sensitive.value(), fieldValue));
                } else if (isSensitiveName(fieldName)) {
                    parts.add(fieldName + "=" + maskSensitive(MaskType.SECRET, fieldValue));
                } else {
                    parts.add(fieldName + "=" + format(fieldValue, depth + 1, visited));
                }
            }
        }
        return type.getSimpleName() + "{" + String.join(", ", parts) + "}";
    }

    /**
     * 按脱敏类型掩码单个字段值。
     *
     * @param type  脱敏类型
     * @param value 字段值
     * @return 脱敏后的字符串，null 返回 null
     */
    private static String maskSensitive(MaskType type, Object value) {
        return value == null ? null : SensitiveMasker.mask(type, String.valueOf(value));
    }

    /**
     * 反射读取字段值，读取失败时返回占位符而不是抛出异常。
     *
     * @param field  字段
     * @param target 目标对象
     * @return 字段值
     */
    private static Object readField(Field field, Object target) {
        try {
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "<unreadable>";
        }
    }

    /**
     * 判断是否为可直接输出的标量类型。
     *
     * @param value 待判断值
     * @return 标量返回 true
     */
    private static boolean isScalar(Object value) {
        return value instanceof CharSequence
                || value instanceof Number
                || value instanceof Boolean
                || value instanceof Character
                || value instanceof Enum<?>
                || value instanceof Temporal
                || value instanceof Date
                || value instanceof UUID;
    }

    /**
     * 判断字段名是否命中敏感字段规则。
     *
     * @param name 字段名
     * @return 命中返回 true
     */
    private static boolean isSensitiveName(String name) {
        return name != null && SENSITIVE_FIELD_NAME.matcher(name).matches();
    }
}
