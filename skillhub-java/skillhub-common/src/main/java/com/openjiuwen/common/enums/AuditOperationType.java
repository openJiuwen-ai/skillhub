package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 审计操作类型。
 */
@Getter
public enum AuditOperationType implements StringCodeEnum {

    PUBLISH("publish", "资产发布"),
    REVIEW_APPROVE("review_approve", "审核通过"),
    REVIEW_REJECT("review_reject", "审核驳回"),
    REVIEW_FLOW_SAVE("review_flow_save", "审核流程保存"),
    REVIEW_FLOW_TOGGLE("review_flow_toggle", "审核流程启停"),
    REVIEW_FLOW_DELETE("review_flow_delete", "审核流程删除"),
    SCAN_ENDPOINT_SAVE("scan_endpoint_save", "扫描服务保存"),
    SCAN_ENDPOINT_DELETE("scan_endpoint_delete", "扫描服务删除"),
    VERSION_OFFLINE("version_offline", "版本下架"),
    VERSION_RESTORE("version_restore", "版本恢复"),
    VERSION_DELETE("version_delete", "版本删除"),
    DRAFT_CLEANUP("draft_cleanup", "过期草稿清理"),
    ASSET_OFFLINE("asset_offline", "资产下架"),
    ASSET_RESTORE("asset_restore", "资产恢复"),
    ASSET_DEPRECATE("asset_deprecate", "资产废弃"),
    ASSET_DELETE("asset_delete", "资产物理删除"),
    OTHER("other", "其他操作");

    /** 对外字符串编码 */
    @JsonValue
    private final String code;

    /** 中文展示名 */
    private final String label;

    /**
     * 构造枚举。
     *
     * @param code  对外字符串编码
     * @param label 中文展示名
     */
    AuditOperationType(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /**
     * 按对外字符串编码反序列化。
     *
     * @param code 对外字符串编码
     * @return 枚举常量
     */
    @JsonCreator
    public static AuditOperationType fromCode(String code) {
        return StringCodeEnums.fromCode(AuditOperationType.class, code);
    }
}
