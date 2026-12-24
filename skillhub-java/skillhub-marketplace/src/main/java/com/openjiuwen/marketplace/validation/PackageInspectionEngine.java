package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.enums.AssetType;
import com.openjiuwen.common.enums.StringCodeEnums;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;

/**
 * 可复用的资产包检查引擎：上传校验与审核内置扫描共用同一套 ZIP 解析、元数据解析和六类资产规则。
 *
 * <p>该组件只负责确定性的静态检查，不执行包内代码、不访问网络。上传流程通过
 * {@link ValidationPipeline} 调用，审核扫描可直接注入本组件复用检查能力。</p>
 */
@Component
public class PackageInspectionEngine {
    private final PackageValidationProperties limits;
    private final AssetPackageRules rules;

    /**
     * 注入统一限制和六类资产策略，不依赖对象存储开关。
     *
     * @param limits 包校验资源限制
     * @param rules  六类资产专属规则
     */
    public PackageInspectionEngine(PackageValidationProperties limits, AssetPackageRules rules) {
        this.limits = limits;
        this.rules = rules;
    }

    /**
     * 校验完整 ZIP，调用方负责关闭输入流和返回句柄。
     *
     * @param input    完整包输入流，不允许只上传 manifest 或文件夹
     * @param filename 原文件名，必须以 .zip 结尾
     * @param context  业务层提供的可信身份与预期标识，不从包内 author 推导发布者
     * @return 可读取文件的已校验包，消费完成后必须关闭
     */
    public ValidatedPackage validate(InputStream input, String filename, PackageValidationContext context) {
        Objects.requireNonNull(context, "context");
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw PackageArchive.invalid("ZIP_EXTENSION", "", "file", "仅支持 .zip 资产包");
        }
        PackageArchive archive = PackageArchive.read(input, limits);
        boolean success = false;
        try {
            // 将存储回执和实际原始字节比较，避免暂存被替换或元数据漂移。
            if ((context.expectedSize() != null && context.expectedSize() != archive.size())
                    || (context.expectedSha256() != null && !context.expectedSha256().equalsIgnoreCase(archive.sha256()))) {
                throw PackageArchive.invalid("ARTIFACT_INTEGRITY", "", "file", "ZIP 与上传回执的长度或 SHA-256 不一致");
            }
            PackageLayout layout = PackageLayout.locate(archive);
            String root = layout.root();
            SafePackageParser parser = new SafePackageParser(limits);
            String pluginPath = layout.path("plugin.yaml");
            Map<String, Object> plugin = parser.yaml(parser.text(archive, pluginPath, limits.getMaxConfigBytes()), pluginPath);
            PackageInspection metadata = new PackageInspection(archive, parser, root, "", "", plugin, Map.of(), context);
            String name = metadata.string(plugin.get("name"), "name");
            String version = metadata.string(plugin.get("version"), "version");
            require(name.length() <= 128 && name.matches("[a-z0-9]+(?:-[a-z0-9]+)*"), "PACKAGE_NAME", "name", "包名只能包含小写字母、数字和连字符");
            require(version.length() <= 50 && version.matches("[0-9]+\\.[0-9]+\\.[0-9]+"), "PACKAGE_VERSION", "version", "版本必须是 x.y.z 三段数字");
            String displayName = metadata.string(plugin.get("display_name"), "display_name");
            require(displayName.length() <= 255, "FIELD_LENGTH", "display_name", "显示名超过长度上限");
            String description = metadata.string(plugin.get("description"), "description");
            require(plugin.get("runtime") instanceof Map<?, ?>, "FIELD_REQUIRED", "runtime", "必须声明 runtime 对象");
            String runtime = metadata.string(((Map<?, ?>) plugin.get("runtime")).get("type"), "runtime.type");
            require(plugin.get("metadata") instanceof Map<?, ?>, "FIELD_REQUIRED", "metadata", "必须声明 metadata 对象");
            Map<?, ?> declared = (Map<?, ?>) plugin.get("metadata");
            String author = metadata.string(declared.get("author"), "metadata.author");
            List<String> tags = tags(declared.get("tags"), metadata);
            Map<String, Object> frontmatter = Map.of();
            AssetType type;
            if (runtime.equals("skill")) {
                frontmatter = parser.frontmatter(archive, root.isEmpty() ? "SKILL.md" : layout.path(name + "/SKILL.md"));
                Object kind = frontmatter.get("kind");
                type = "team-skill".equals(kind) || "swarm-skill".equals(kind) ? AssetType.SWARM_SKILL : AssetType.SKILL;
                require(type != AssetType.SKILL || !frontmatter.containsKey("roles"), "SKILL_KIND", "kind", "多角色技能必须声明团队 kind");
            } else {
                try { type = StringCodeEnums.fromCode(AssetType.class, runtime); }
                catch (IllegalArgumentException ex) { throw PackageArchive.invalid("ASSET_TYPE", "plugin.yaml", "runtime.type", "不支持的资产类型"); }
                require(type != AssetType.SWARM_SKILL, "ASSET_TYPE", "runtime.type", "团队技能的 runtime.type 应为 skill");
            }
            layout.requireType(type, archive);
            require(context.expectedName() == null || context.expectedName().equals(name), "EXPECTED_NAME", "name", "包名与业务预期不一致");
            require(context.expectedVersion() == null || context.expectedVersion().equals(version), "EXPECTED_VERSION", "version", "版本与业务预期不一致");
            require(context.expectedType() == null || context.expectedType() == type, "EXPECTED_TYPE", "assetType", "识别类型与业务预期不一致");
            rules.validate(type, new PackageInspection(archive, parser, root, name, version, plugin, frontmatter, context));
            validateIcon(archive, root);
            List<PackageFileInfo> files = archive.files().stream().map(f -> new PackageFileInfo(
                    layout.relative(f.path()), f.fileSize(), f.fileSha256(), f.contentType(), f.path().equals(layout.path("icon.png"))))
                    .sorted(Comparator.comparing(PackageFileInfo::path)).toList();
            var result = new PackageValidationResult(type, name, displayName, description, version, author, tags,
                    archive.size(), archive.sha256(), files, archive.warnings());
            success = true;
            return new ValidatedPackage(archive, result, root);
        } finally {
            if (!success) archive.close();
        }
    }

    /** 原始标签只解析为只读列表，字典行与资产持久化交给发布服务。 */
    private List<String> tags(Object value, PackageInspection p) {
        if (value == null) return List.of();
        p.require(value instanceof List<?>, "FIELD_ARRAY", "metadata.tags", "标签必须是字符串数组");
        List<String> result = new ArrayList<>();
        for (Object tag : (List<?>) value) {
            String text = p.string(tag, "metadata.tags");
            if (!result.contains(text)) result.add(text);
        }
        return List.copyOf(result);
    }

    /** PNG 图标先检查大小、签名和 IHDR 尺寸，再解码校验，限制像素内存。 */
    private void validateIcon(PackageArchive archive, String root) {
        String path = PackageLayout.join(root, "icon.png");
        if (!archive.contains(path, false)) return;
        try (var stream = archive.open(path)) {
            byte[] bytes = stream.readNBytes(limits.getMaxIconBytes() + 1);
            require(bytes.length <= limits.getMaxIconBytes() && bytes.length >= 24,
                    "ICON_SIZE", "icon.png", "图标体积超过上限或文件不完整");
            byte[] png = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
            require(Arrays.equals(Arrays.copyOf(bytes, 8), png), "ICON_FORMAT", "icon.png", "图标必须是 PNG");
            var header = java.nio.ByteBuffer.wrap(bytes);
            int width = header.getInt(16);
            int height = header.getInt(20);
            require(width > 0 && height > 0 && width <= 2048 && height <= 2048,
                    "ICON_DIMENSIONS", "icon.png", "图标宽高必须在 1 至 2048 像素之间");
            var image = ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            require(image != null && image.getWidth() == width && image.getHeight() == height,
                    "ICON_FORMAT", "icon.png", "图标无法解码");
        } catch (IOException ex) {
            throw PackageArchive.invalid("ICON_FORMAT", "icon.png", "file", "图标无法完整读取或解码");
        }
    }

    /** 管线通用字段检查，提示不携带配置原值。 */
    private static void require(boolean condition, String rule, String field, String message) {
        if (!condition) throw PackageArchive.invalid(rule, "plugin.yaml", field, message);
    }
}
