package com.openjiuwen.governance.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.openjiuwen.common.enums.NotificationType;
import com.openjiuwen.common.enums.StringCodeEnum;
import com.openjiuwen.common.enums.StringCodeEnums;
import lombok.Getter;

/**
 * 通知事件来源类型。
 *
 * <p>覆盖审核、群组、授权、系统四类事件；授权事件在站内通知表中归入 {@code group} 类型，
 * 以保持 {@code site_notifications.type} 的 review / group / system 口径。
 */
@Getter
public enum NotificationEventType implements StringCodeEnum {

    REVIEW("review", "审核", NotificationType.REVIEW),
    GROUP("group", "群组", NotificationType.GROUP),
    GRANT("grant", "授权", NotificationType.GROUP),
    SYSTEM("system", "系统", NotificationType.SYSTEM);

    /** 对外字符串编码 */
    @JsonValue
    private final String code;

    /** 中文展示名 */
    private final String label;

    /** 落库通知类型 */
    private final NotificationType notificationType;

    /**
     * 构造枚举。
     *
     * @param code             对外字符串编码
     * @param label            中文展示名
     * @param notificationType 落库通知类型
     */
    NotificationEventType(String code, String label, NotificationType notificationType) {
        this.code = code;
        this.label = label;
        this.notificationType = notificationType;
    }

    /**
     * 按对外字符串编码反序列化。
     *
     * @param code 对外字符串编码
     * @return 枚举常量
     */
    @JsonCreator
    public static NotificationEventType fromCode(String code) {
        return StringCodeEnums.fromCode(NotificationEventType.class, code);
    }
}
