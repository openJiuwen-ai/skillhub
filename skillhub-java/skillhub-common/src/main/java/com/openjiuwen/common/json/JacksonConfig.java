package com.openjiuwen.common.json;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.openjiuwen.common.constant.TimeConstants;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateDeserializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalTimeSerializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.TimeZone;

/**
 * 全局 JSON 序列化规则。
 *
 * <p>约定：
 * <ul>
 *     <li>时区固定为 Asia/Shanghai</li>
 *     <li>LocalDateTime / java.util.Date 格式为 {@code yyyy-MM-dd HH:mm:ss}，
 *         LocalDate 为 {@code yyyy-MM-dd}，LocalTime 为 {@code HH:mm:ss}</li>
 *     <li>包装类型 {@code Long} 序列化为字符串，避免前端 JS 丢失雪花 ID 精度；
 *         基本类型 {@code long}（如分页 total）保持数值</li>
 *     <li>实现 {@code StringCodeEnum} 的枚举通过 {@code @JsonValue/@JsonCreator} 按
 *         {@code getCode()} 字符串编码序列化和反序列化；其余普通枚举按名称（name）；
 *         未知枚举值按反序列化失败处理（HTTP 400）</li>
 *     <li>null 字段默认保留输出，不省略</li>
 *     <li>反序列化忽略未知字段，兼容前端多传字段</li>
 * </ul>
 */
@Configuration
public class JacksonConfig {

    /** 日期时间格式 */
    public static final String DATE_TIME_PATTERN = TimeConstants.DATE_TIME_PATTERN;

    /** 日期格式 */
    public static final String DATE_PATTERN = TimeConstants.DATE_PATTERN;

    /** 时间格式 */
    public static final String TIME_PATTERN = TimeConstants.TIME_PATTERN;

    /** 默认时区 */
    public static final String TIME_ZONE = TimeConstants.ZONE_ID;

    /**
     * 注册全局 Jackson 序列化/反序列化规则。
     *
     * @return ObjectMapper 构建定制器
     */
    @Bean
    public Jackson2ObjectMapperBuilderCustomizer skillHubJackson2ObjectMapperBuilderCustomizer() {
        DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern(DATE_TIME_PATTERN);
        DateTimeFormatter dateFormatter = DateTimeFormatter.ofPattern(DATE_PATTERN);
        DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern(TIME_PATTERN);
        return builder -> {
            builder.timeZone(TimeZone.getTimeZone(TIME_ZONE));
            builder.simpleDateFormat(DATE_TIME_PATTERN);

            // 包装类型 Long 转字符串；基本类型 long 保持数值，保证分页 total 等字段仍是 number
            builder.serializerByType(Long.class, ToStringSerializer.instance);

            builder.serializerByType(LocalDateTime.class, new LocalDateTimeSerializer(dateTimeFormatter));
            builder.deserializerByType(LocalDateTime.class, new LocalDateTimeDeserializer(dateTimeFormatter));
            builder.serializerByType(LocalDate.class, new LocalDateSerializer(dateFormatter));
            builder.deserializerByType(LocalDate.class, new LocalDateDeserializer(dateFormatter));
            builder.serializerByType(LocalTime.class, new LocalTimeSerializer(timeFormatter));
            builder.deserializerByType(LocalTime.class, new LocalTimeDeserializer(timeFormatter));

            builder.serializationInclusion(JsonInclude.Include.ALWAYS);
            builder.featuresToDisable(
                    SerializationFeature.WRITE_DATES_AS_TIMESTAMPS,
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES
            );
        };
    }
}
