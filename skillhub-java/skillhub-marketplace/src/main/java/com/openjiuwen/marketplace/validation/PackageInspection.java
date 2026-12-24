package com.openjiuwen.marketplace.validation;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;

/** 单次校验的内部上下文，集中处理配置字段与包内相对引用。 */
record PackageInspection(PackageArchive archive, SafePackageParser parser, String root, String name, String version,
                         Map<String, Object> plugin, Map<String, Object> frontmatter, PackageValidationContext context) {
    /** Skill资源锚定ZIP根目录，其他类型锚定原内层资源根，不能借助../越界。 */
    String inner() { return root.isEmpty() ? "" : PackageLayout.join(root, name); }
    /** 读取内层主清单。 */
    JsonNode manifest() { return parser.json(archive, PackageLayout.join(inner(), "manifest.json")); }

    /** 校验清单声明的文件或目录，按需解析 YAML/JSON 防止隐藏的畸形配置。 */
    void reference(String relative, boolean directory, String field) {
        PackageArchive.safePath(relative, false);
        String path = PackageLayout.join(inner(), relative);
        require(archive.contains(path, directory), "REFERENCE_MISSING", field, "引用的文件或目录不存在");
        if (!directory && relative.endsWith(".json")) parser.json(archive, path);
        if (!directory && (relative.endsWith(".yaml") || relative.endsWith(".yml"))) {
            parser.yaml(parser.text(archive, path, parser.maxConfigBytes()), path);
        }
    }

    /** 递归识别清单的 file/dir 资源描述，不将普通名称误作文件路径。 */
    void resources(JsonNode node, String field) {
        if (node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                String key = entry.getKey();
                if (key.equals("file") || key.equals("dir")) {
                    reference(string(entry.getValue(), field + "." + key), key.equals("dir"), field + "." + key);
                } else resources(entry.getValue(), field + "." + key);
            });
        } else if (node.isArray()) {
            for (JsonNode child : node) resources(child, field + "[]");
        }
    }

    /** 错误只定位字段，不输出配置值。 */
    void require(boolean condition, String rule, String field, String message) {
        if (!condition) throw PackageArchive.invalid(rule, inner(), field, message);
    }

    /** JSON 必填字符串，不允许数字和布尔值自动转换。 */
    String string(JsonNode node, String field) {
        require(node != null && node.isTextual() && !node.textValue().isBlank(), "FIELD_REQUIRED", field, "必须是非空字符串");
        return node.textValue();
    }

    /** YAML 必填字符串，不允许隐式类型导致标识变化。 */
    String string(Object value, String field) {
        require(value instanceof String && !((String) value).isBlank(), "FIELD_REQUIRED", field, "必须是非空字符串");
        return (String) value;
    }

    /** 读取非空字符串列表并拒绝重复项，用于专家团引用与标签。 */
    List<String> strings(JsonNode node, String field, boolean required) {
        if (node == null && !required) return List.of();
        require(node != null && node.isArray() && (!required || !node.isEmpty()), "FIELD_ARRAY", field, "必须是字符串数组");
        List<String> result = new ArrayList<>();
        for (JsonNode item : node) {
            String value = string(item, field);
            require(!result.contains(value), "REFERENCE_DUPLICATE", field, "数组不能包含重复引用");
            result.add(value);
        }
        return List.copyOf(result);
    }
}
