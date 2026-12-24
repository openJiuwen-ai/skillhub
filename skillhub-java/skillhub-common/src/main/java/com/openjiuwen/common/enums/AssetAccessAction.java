package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 资产读取动作。管理、审核及授权写操作继续由相应业务入口校验，在线体验本期禁用。 */
@Getter
@RequiredArgsConstructor
public enum AssetAccessAction implements StringCodeEnum {
    VIEW("VIEW", "查看资产"),
    LIST_FILES("LIST_FILES", "查询文件清单"),
    PREVIEW("PREVIEW", "预览文件"),
    DOWNLOAD("DOWNLOAD", "下载制品"),
    PLAYGROUND("PLAYGROUND", "在线体验");

    /** 跨模块及 JSON 使用的稳定动作编码。 */
    @JsonValue
    private final String code;
    /** 动作中文名称。 */
    private final String label;

    /** 按公共编码转换，不接受枚举序号。 */
    @JsonCreator
    public static AssetAccessAction fromCode(String code) {
        return StringCodeEnums.fromCode(AssetAccessAction.class, code);
    }
}
