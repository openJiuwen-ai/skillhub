package com.openjiuwen.marketplace.validation;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 专用安全解析器，不改变全局 ObjectMapper，拒绝 YAML 自定义对象、别名及重复键。 */
final class SafePackageParser {
    private final PackageValidationProperties limits;
    private final ObjectMapper json;

    /** 为不可信包设置独立 JSON 深度、字符串长度和重复键限制。 */
    SafePackageParser(PackageValidationProperties limits) {
        this.limits = limits;
        this.json = new ObjectMapper(JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(limits.getMaxDepth())
                        .maxStringLength(limits.getMaxConfigBytes()).build()).build());
    }

    /** 提供同一配置大小上限，供清单引用解析复用。 */
    int maxConfigBytes() { return limits.getMaxConfigBytes(); }

    /** 有界读取配置并强制 UTF-8，错误不回显正文及解析器堆栈。 */
    String text(PackageArchive archive, String path, int maximum) {
        try (var stream = archive.open(path)) {
            byte[] bytes = stream.readNBytes(maximum + 1);
            if (bytes.length > maximum) {
                throw PackageArchive.invalid("CONFIG_SIZE", path, "file", "配置文件超过大小上限");
            }
            return decode(bytes, path);
        } catch (IOException ex) {
            throw PackageArchive.invalid("CONFIG_READ", path, "file", "配置读取失败");
        }
    }

    /** SKILL.md 仅读取有界头部，避免将完整说明文档载入内存。 */
    Map<String, Object> frontmatter(PackageArchive archive, String path) {
        try (var stream = archive.open(path)) {
            byte[] prefix = stream.readNBytes(limits.getMaxFrontmatterBytes() + 1);
            // ISO-8859-1 一字节一字符定位分隔符，截出 YAML 后再严格解码 UTF-8。
            String raw = new String(prefix, StandardCharsets.ISO_8859_1).replace("\r\n", "\n").replace('\r', '\n');
            if (!raw.startsWith("---\n")) {
                throw PackageArchive.invalid("FRONTMATTER", path, "frontmatter", "必须以 YAML frontmatter 开始");
            }
            int end = raw.indexOf("\n---", 4);
            if (end < 0 || (end + 4 < raw.length() && raw.charAt(end + 4) != '\n')) {
                throw PackageArchive.invalid("FRONTMATTER", path, "frontmatter", "头部缺少结束分隔符或超过大小上限");
            }
            byte[] yaml = raw.substring(4, end).getBytes(StandardCharsets.ISO_8859_1);
            return yaml(decode(yaml, path), path);
        } catch (IOException ex) {
            throw PackageArchive.invalid("CONFIG_READ", path, "frontmatter", "头部读取失败");
        }
    }

    /** 使用 SafeConstructor，同时限制节点量、深度、别名、重复键和多文档输入。 */
    Map<String, Object> yaml(String text, String path) {
        try {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(0);
            options.setNestingDepthLimit(limits.getMaxDepth());
            options.setCodePointLimit(limits.getMaxConfigBytes());
            Yaml parser = new Yaml(new SafeConstructor(options));
            Node root = parser.compose(new java.io.StringReader(text));
            checkNodes(root, new int[]{0}, 0, path);
            Object loaded = parser.load(text);
            if (!(loaded instanceof Map<?, ?> map) || map.keySet().stream().anyMatch(k -> !(k instanceof String))) {
                throw PackageArchive.invalid("YAML_OBJECT", path, "", "YAML 根节点必须是字符串键对象");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put((String) k, v));
            return result;
        } catch (PackageValidationException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw PackageArchive.invalid("YAML_SYNTAX", path, "", "YAML 格式非法、键重复或包含不安全结构");
        }
    }

    /** 显式拒绝锚点/别名与过量节点，包括标量别名及循环引用。 */
    private void checkNodes(Node node, int[] count, int depth, String path) {
        if (node == null) return;
        if (++count[0] > limits.getMaxYamlNodes() || depth > limits.getMaxDepth() || node.getAnchor() != null) {
            throw PackageArchive.invalid("YAML_LIMIT", path, "", "YAML 节点、深度超限或使用了锚点");
        }
        if (node instanceof MappingNode mapping) {
            for (NodeTuple tuple : mapping.getValue()) {
                checkNodes(tuple.getKeyNode(), count, depth + 1, path);
                checkNodes(tuple.getValueNode(), count, depth + 1, path);
            }
        } else if (node instanceof SequenceNode sequence) {
            for (Node child : sequence.getValue()) checkNodes(child, count, depth + 1, path);
        }
    }

    /** JSON 入口必须为对象，禁止重复键、尾随数据与超深结构。 */
    JsonNode json(PackageArchive archive, String path) {
        try (var parser = json.createParser(text(archive, path, limits.getMaxConfigBytes()))) {
            JsonNode node = json.readTree(parser);
            if (node == null || !node.isObject() || parser.nextToken() != null) {
                throw PackageArchive.invalid("JSON_OBJECT", path, "", "JSON 必须是单个对象");
            }
            return node;
        } catch (IOException ex) {
            throw PackageArchive.invalid("JSON_SYNTAX", path, "", "JSON 格式非法、键重复或结构超限");
        }
    }

    /** 非法编码直接失败，不使用替换字符改变名称或引用。 */
    private static String decode(byte[] bytes, String path) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            throw PackageArchive.invalid("CONFIG_ENCODING", path, "", "配置必须使用 UTF-8 编码");
        }
    }
}
