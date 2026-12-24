package com.openjiuwen.marketplace.validation;

import com.openjiuwen.common.enums.AssetType;

/** 包路径定位：普通Skill只用ZIP根目录，其他类型保留其独立的外层根及内层资源规范。 */
record PackageLayout(String root) {
    /** 定位唯一入口；仅定位目录，不把旧Skill自动转换成新格式。 */
    static PackageLayout locate(PackageArchive archive) {
        if (archive.contains("plugin.yaml", false)) return new PackageLayout("");
        var plugins = archive.files().stream().map(PackageFileInfo::path)
                .filter(path -> path.split("/").length == 2 && path.endsWith("/plugin.yaml")).toList();
        if (plugins.size() != 1) throw PackageArchive.invalid("PACKAGE_ROOT", "plugin.yaml", "file", "包入口plugin.yaml缺失或存在多个入口");
        String root = plugins.get(0).substring(0, plugins.get(0).indexOf('/'));
        if (archive.files().stream().anyMatch(file -> !file.path().startsWith(root + "/"))) {
            throw PackageArchive.invalid("PACKAGE_ROOT", "plugin.yaml", "file", "资产包存在多个包根");
        }
        return new PackageLayout(root);
    }

    /** 普通Skill拒绝旧布局；其他类型不因Skill样例变更而接受未经定义的新布局。 */
    void requireType(AssetType type, PackageArchive archive) {
        if (type == AssetType.SKILL) {
            if (!root.isEmpty()) throw PackageArchive.invalid("PACKAGE_ROOT", "plugin.yaml", "file", "Skill仅支持ZIP根目录平铺格式，不支持旧目录结构");
            SkillFlatPackageFormat.requirePaths(archive.files().stream().map(PackageFileInfo::path).toList());
        } else if (root.isEmpty()) {
            throw PackageArchive.invalid("PACKAGE_ROOT", "plugin.yaml", "file", "当前平铺格式仅用于普通Skill");
        }
    }

    /** 生成包根下实际条目路径，根目录为空时不会拼出以斜杠开头的路径。 */
    String path(String relative) { return join(root, relative); }

    /** 普通Skill文件清单保留原始ZIP相对路径；其他类型仅移除外层目录。 */
    String relative(String actual) { return root.isEmpty() ? actual : actual.substring(root.length() + 1); }

    /** 只用于已校验相对路径的拼接，不对用户路径进行宽松归一化。 */
    static String join(String parent, String child) {
        return parent.isEmpty() ? child : child.isEmpty() ? parent : parent + "/" + child;
    }
}
