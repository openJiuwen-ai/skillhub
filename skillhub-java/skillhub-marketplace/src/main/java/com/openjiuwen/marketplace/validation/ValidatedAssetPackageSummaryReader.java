package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.search.AssetPackageSummaryReader;
import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.StringCodeEnums;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.io.InputStream;

/** 索引只读取既有包内摘要；复用安全归档及JSON解析，不重跑可能随时间变化的外部引用校验。 */
@Service
@RequiredArgsConstructor
public class ValidatedAssetPackageSummaryReader implements AssetPackageSummaryReader {
    private final PackageValidationProperties limits;

    /** 验证完整包指纹，普通Skill严格使用平铺路径，其他类型只保留原有独立布局。 */
    @Override public String read(InputStream input, String expectedName, long expectedSize, String expectedSha256) {
        try (var archive = PackageArchive.read(input, limits)) {
            if (archive.size() != expectedSize || expectedSha256 == null || !archive.sha256().equalsIgnoreCase(expectedSha256)) {
                throw PackageArchive.invalid("ARTIFACT_INTEGRITY", "", "file", "索引源包与数据库大小或摘要不一致");
            }
            if (expectedName == null || !expectedName.matches("[a-z0-9]+(?:-[a-z0-9]+)*")) {
                throw PackageArchive.invalid("PACKAGE_ROOT", "", "file", "索引源包根或包名不合法");
            }
            var layout = PackageLayout.locate(archive);
            var parser = new SafePackageParser(limits);
            var plugin = parser.yaml(parser.text(archive, layout.path("plugin.yaml"), limits.getMaxConfigBytes()), layout.path("plugin.yaml"));
            if (!expectedName.equals(plugin.get("name")) || !(plugin.get("runtime") instanceof java.util.Map<?, ?> runtime)
                    || !(runtime.get("type") instanceof String typeCode)) {
                throw PackageArchive.invalid("PACKAGE_ROOT", "plugin.yaml", "name", "索引源包名称或类型不合法");
            }
            AssetType type = StringCodeEnums.fromCodeOrNull(AssetType.class, typeCode);
            java.util.Map<String, Object> frontmatter = java.util.Map.of();
            if ("skill".equals(typeCode)) {
                String skill = layout.root().isEmpty() ? "SKILL.md" : layout.path(expectedName + "/SKILL.md");
                frontmatter = parser.frontmatter(archive, skill);
                Object kind = frontmatter.get("kind");
                type = "team-skill".equals(kind) || "swarm-skill".equals(kind) ? AssetType.SWARM_SKILL : AssetType.SKILL;
            }
            if (type == null) throw PackageArchive.invalid("ASSET_TYPE", "plugin.yaml", "runtime.type", "索引源包类型不支持");
            layout.requireType(type, archive);
            if (type == AssetType.SKILL) {
                if (!(plugin.get("version") instanceof String version) || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
                    throw PackageArchive.invalid("PACKAGE_VERSION", "plugin.yaml", "version", "索引源包版本不合法");
                }
                SkillFlatPackageFormat.validate(new PackageInspection(archive, parser, "", expectedName, version, plugin,
                        frontmatter, PackageValidationContext.empty()));
            }
            String path = layout.root().isEmpty() ? "manifest.json" : layout.path(expectedName + "/manifest.json");
            if (!archive.contains(path, false)) return "";
            var summary = parser.json(archive, path).get("summary");
            if (summary == null || summary.isNull()) return "";
            if (!summary.isTextual()) throw PackageArchive.invalid("FIELD_STRING", path, "summary", "包内摘要必须是字符串");
            return summary.textValue();
        }
    }
}
