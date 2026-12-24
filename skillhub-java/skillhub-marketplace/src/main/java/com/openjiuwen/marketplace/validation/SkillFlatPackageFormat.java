package com.openjiuwen.marketplace.validation;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.List;
import java.util.Set;

/** 普通Skill平铺包的路径和静态配置约束；上传、草稿送审及审核共用，不执行脚本。 */
public final class SkillFlatPackageFormat {
    private static final Set<String> PARAMETER_TYPES = Set.of("string", "boolean", "integer", "number", "object", "array");

    private SkillFlatPackageFormat() { }

    /** 要求主配置和说明位于ZIP根目录且唯一；仅有同名嵌套文件不能作为新格式包。 */
    public static void requirePaths(Collection<String> paths) {
        if (paths == null || !paths.contains("plugin.yaml") || !paths.contains("SKILL.md")
                || paths.stream().anyMatch(path -> path == null || path.isBlank())
                || paths.stream().filter(path -> marker(path, "plugin.yaml") || marker(path, "plugin.yml")).count() != 1
                || paths.stream().filter(path -> marker(path, "SKILL.md")).count() != 1) {
            throw PackageArchive.invalid("PACKAGE_ROOT", "plugin.yaml", "file", "Skill必须使用唯一根目录plugin.yaml和SKILL.md，不支持旧格式或混合布局");
        }
    }

    /** 按文件名识别重复主配置，大小写变体也不能绕过唯一入口规则。 */
    private static boolean marker(String path, String name) {
        return path.substring(path.lastIndexOf('/') + 1).equalsIgnoreCase(name);
    }

    /** 校验示例中的脚本入口、参数声明和可选头部版本，原配置仍保留在原始ZIP内。 */
    static void validate(PackageInspection p) {
        p.require(p.name().equals(p.string(p.frontmatter().get("name"), "name")), "SKILL_NAME", "name", "技能名与包名不一致");
        p.string(p.frontmatter().get("description"), "description");
        Object kind = p.frontmatter().get("kind");
        p.require((kind == null || "skill".equals(kind)) && !p.frontmatter().containsKey("roles"),
                "SKILL_KIND", "kind", "普通Skill不能声明团队类型或角色");
        if (p.frontmatter().containsKey("version")) {
            p.require(p.version().equals(p.string(p.frontmatter().get("version"), "version")),
                    "SKILL_VERSION", "version", "SKILL.md版本与plugin.yaml不一致");
        }
        String entry = p.string(p.plugin().get("entry"), "entry");
        p.reference(entry, false, "entry");
        Object input = p.plugin().get("input");
        p.require(input instanceof Map<?, ?>, "FIELD_REQUIRED", "input", "必须声明input对象");
        Object params = ((Map<?, ?>) input).get("params");
        p.require(params instanceof List<?>, "FIELD_ARRAY", "input.params", "输入参数必须是数组，可为空数组");
        var names = new HashSet<String>();
        for (Object item : (List<?>) params) {
            p.require(item instanceof Map<?, ?>, "FIELD_OBJECT", "input.params", "输入参数必须是对象");
            Map<?, ?> parameter = (Map<?, ?>) item;
            String name = p.string(parameter.get("name"), "input.params.name");
            p.require(name.length() <= 128 && name.matches("[A-Za-z_][A-Za-z0-9_]*") && names.add(name),
                    "SKILL_INPUT_NAME", "input.params.name", "输入参数名称不合法或重复");
            String type = p.string(parameter.get("type"), "input.params.type");
            p.require(PARAMETER_TYPES.contains(type.toLowerCase(Locale.ROOT)), "SKILL_INPUT_TYPE", "input.params.type", "输入参数类型不支持");
            p.string(parameter.get("description"), "input.params.description");
            Object required = parameter.get("required");
            p.require(required == null || required instanceof Boolean || "1".equals(required) || "0".equals(required),
                    "SKILL_INPUT_REQUIRED", "input.params.required", "required只支持布尔值或字符串1/0");
        }
    }
}
