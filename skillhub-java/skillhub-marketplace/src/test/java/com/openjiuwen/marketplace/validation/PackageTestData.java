package com.openjiuwen.marketplace.validation;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipInputStream;

/** 真实设计样例与攻击包构造器，只用于测试，不经过网络及真实存储。 */
public final class PackageTestData {
    private PackageTestData() { }

    /** 生成当前测试输入：普通Skill使用平铺夹具，其他五类使用各自的样例布局。 */
    public static byte[] sample(String name) throws IOException {
        return name.equals("skill-sql-reviewer") ? zip(entries(name)) : legacySample(name);
    }

    /** 读取未经转换的测试样例 ZIP；仅供旧 Skill 拒绝测试和其他五类夹具使用，生产不转换旧包。 */
    public static byte[] legacySample(String name) throws IOException {
        try (InputStream input = PackageTestData.class.getResourceAsStream("/packages/import-samples/" + name + ".zip")) {
            if (input == null) throw new IOException("缺少测试样例: " + name);
            return input.readAllBytes();
        }
    }

    /** 展开测试包为内存条目，供定点替换 manifest 与恶意路径。 */
    public static Map<String, byte[]> entries(String name) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(legacySample(name)))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory()) result.put(entry.getName(), zip.readAllBytes());
            }
        }
        if (name.equals("skill-sql-reviewer")) {
            Map<String, byte[]> flat = new LinkedHashMap<>();
            String outer = name + "/", inner = outer + name + "/";
            result.forEach((path, bytes) -> flat.put(path.startsWith(inner) ? path.substring(inner.length()) : path.substring(outer.length()), bytes));
            String plugin = new String(flat.get("plugin.yaml"), StandardCharsets.UTF_8)
                    + "\nentry: scripts/review.py\ninput:\n  params: []\n";
            flat.put("plugin.yaml", plugin.getBytes(StandardCharsets.UTF_8));
            return flat;
        }
        return result;
    }

    /** 使用 Commons 构造允许重复条目的 ZIP，以覆盖 JDK ZipOutputStream 无法构造的攻击输入。 */
    public static byte[] zip(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (var zip = new ZipArchiveOutputStream(output)) {
            for (var file : files.entrySet()) {
                zip.putArchiveEntry(new ZipArchiveEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeArchiveEntry();
            }
        }
        return output.toByteArray();
    }

    /** 仅修改目标文本文件，不改动 ZIP 其余有效结构。 */
    public static byte[] replace(String sample, String suffix, String before, String after) throws IOException {
        var files = entries(sample);
        String path = files.keySet().stream().filter(p -> p.endsWith(suffix)).findFirst().orElseThrow();
        String text = new String(files.get(path), StandardCharsets.UTF_8);
        if (!text.contains(before)) throw new IllegalArgumentException("测试替换目标不存在");
        files.put(path, text.replace(before, after).getBytes(StandardCharsets.UTF_8));
        return zip(files);
    }
}
