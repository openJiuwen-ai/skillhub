package com.openjiuwen.common.constant;

import java.time.ZoneId;

/**
 * 时间公共常量。全系统统一使用北京时间（Asia/Shanghai）。
 */
public final class TimeConstants {

    /** 默认时区 ID */
    public static final String ZONE_ID = "Asia/Shanghai";

    /** 默认时区 */
    public static final ZoneId ZONE = ZoneId.of(ZONE_ID);

    /** 日期时间格式 */
    public static final String DATE_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    /** 日期格式 */
    public static final String DATE_PATTERN = "yyyy-MM-dd";

    /** 时间格式 */
    public static final String TIME_PATTERN = "HH:mm:ss";

    /** 工具类禁止实例化。 */
    private TimeConstants() {
    }
}
