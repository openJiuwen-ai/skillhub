package com.openjiuwen.common.security;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.openjiuwen.common.enums.StringCodeEnum;
import com.openjiuwen.common.enums.StringCodeEnums;
import lombok.Getter;

/**
 * 资源访问动作。
 *
 * <p>动作与设计文档中的 AccessEvaluator 一致：VIEW、LIST_FILES、PREVIEW、DOWNLOAD、
 * PLAYGROUND（本期恒关闭）、MANAGE、REVIEW、GRANT。
 */
@Getter
public enum AccessAction implements StringCodeEnum {

    /** 查看资产 / 版本详情 */
    VIEW("view", "查看详情"),

    /** 查看版本包内文件清单 */
    LIST_FILES("list_files", "查看文件清单"),

    /** 预览文件 */
    PREVIEW("preview", "预览"),

    /** 下载资产包 */
    DOWNLOAD("download", "下载"),

    /** 在线体验，本期恒关闭 */
    PLAYGROUND("playground", "在线体验"),

    /** 管理资产 / 群组 */
    MANAGE("manage", "管理"),

    /** 审核资产版本 */
    REVIEW("review", "审核"),

    /** 群组授权 */
    GRANT("grant", "群组授权");

    /** 对外字符串编码 */
    @JsonValue
    private final String code;

    /** 中文说明 */
    private final String label;

    /**
     * 构造动作枚举。
     *
     * @param code  对外字符串编码
     * @param label 中文说明
     */
    AccessAction(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /**
     * 按对外字符串编码反序列化。
     *
     * @param code 动作编码
     * @return 动作枚举
     */
    @JsonCreator
    public static AccessAction fromCode(String code) {
        return StringCodeEnums.fromCode(AccessAction.class, code);
    }
}
