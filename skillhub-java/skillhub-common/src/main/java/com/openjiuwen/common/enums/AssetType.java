package com.openjiuwen.common.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;

/**
 * 资产类型。
 */
@Getter
public enum AssetType implements StringCodeEnum {

    SKILL("skill", "Skill"),
    SWARM_SKILL("swarmskill", "SwarmSkill"),
    AGENT_PLUGIN("agent-plugin", "插件"),
    AGENT_MCP("agent-mcp", "连接器"),
    AGENT_TEMPLATE("agent-template", "专家"),
    AGENT_GROUP("agent-group", "专家团");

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
    AssetType(String code, String label) {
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
    public static AssetType fromCode(String code) {
        return StringCodeEnums.fromCode(AssetType.class, code);
    }
}
