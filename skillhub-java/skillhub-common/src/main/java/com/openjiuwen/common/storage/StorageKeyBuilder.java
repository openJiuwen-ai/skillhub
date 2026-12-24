package com.openjiuwen.common.storage;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/** 对象路径规范，所有路径均相对于私有桶，不接受用户提供的目录分隔符。 */
public final class StorageKeyBuilder {
    /** 工具类禁止实例化。 */
    private StorageKeyBuilder() { }

    /** 构造不可变版本 ZIP 的对象 Key。 */
    public static String packageKey(String assetId, String version) {
        return versionPrefix(assetId, version) + "package.zip";
    }

    /** 构造版本图标 Key。 */
    public static String iconKey(String assetId, String version) {
        return versionPrefix(assetId, version) + "icon.png";
    }

    /** 新上传使用独立UUID目录，保留旧固定路径供已有数据读取。 */
    public static String isolatedVersionPrefix(String assetId, String version, String uploadId) {
        if (!isUploadId(uploadId)) throw new BizException(CommonErrorCode.PARAM_INVALID, "上传ID格式不合法");
        return versionPrefix(assetId, version) + uploadId + "/";
    }

    /** 构造本次上传独有的正式ZIP路径。 */
    public static String packageKey(String assetId, String version, String uploadId) {
        return isolatedVersionPrefix(assetId, version, uploadId) + "package.zip";
    }

    /** 构造本次上传独有的图标路径。 */
    public static String iconKey(String assetId, String version, String uploadId) {
        return isolatedVersionPrefix(assetId, version, uploadId) + "icon.png";
    }

    /** 严格校验路径归属及层级，同时接受旧固定路径和新UUID隔离路径。 */
    public static boolean matchesPackage(String assetId, String version, String key) {
        try {
            if (packageKey(assetId, version).equals(key)) return true;
            if (key == null) return false;
            String[] parts = key.split("/", -1);
            return parts.length == 5 && isUploadId(parts[3]) && packageKey(assetId, version, parts[3]).equals(key);
        } catch (BizException invalid) { return false; }
    }

    /** 判断是否为受本模块管理的ZIP或图标路径，其他对象不参与资产清理。 */
    public static boolean isArtifactKey(String key) {
        if (key == null) return false;
        String[] parts = key.split("/", -1);
        if (parts.length != 4 && parts.length != 5) return false;
        String file = parts[parts.length - 1];
        if (!"package.zip".equals(file) && !"icon.png".equals(file)) return false;
        String zip = key.substring(0, key.lastIndexOf('/') + 1) + "package.zip";
        return matchesPackage(parts[1], parts[2], zip);
    }

    /** ZIP与图标以同目录ZIP的数据库引用作为保留依据，禁止回退到其他上传目录。 */
    public static String packageForArtifact(String key) {
        if (!isArtifactKey(key)) throw new BizException(CommonErrorCode.PARAM_INVALID, "资产对象路径不合法");
        return key.substring(0, key.lastIndexOf('/') + 1) + "package.zip";
    }

    /** 从经校验的实际ZIP路径解析同目录图标，兼容旧数据。 */
    public static String iconForPackage(String key) {
        if (!isArtifactKey(key) || !key.endsWith("/package.zip")) throw new BizException(CommonErrorCode.PARAM_INVALID, "版本包路径不合法");
        return key.substring(0, key.lastIndexOf('/') + 1) + "icon.png";
    }

    /** 新路径只接受服务端生成的标准UUID，不接受任意额外目录。 */
    private static boolean isUploadId(String value) {
        return value != null && value.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}");
    }

    /** 构造版本目录前缀。 */
    public static String versionPrefix(String assetId, String version) {
        segment(assetId);
        if (version == null || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "版本号必须为三段数字");
        }
        return "pkg/" + assetId + "/" + version + "/";
    }

    /** 构造上传暂存 ZIP Key。 */
    public static String tempPackageKey(String uploadId) {
        return "tmp/upload/" + segment(uploadId) + "/package.zip";
    }

    /** 构造检索构建清单 Key。 */
    public static String indexManifestKey(String group, String buildId) {
        return "index/" + segment(group) + "/" + segment(buildId) + "/manifest.json";
    }

    /** 构造统计导出文件 Key。 */
    public static String exportKey(LocalDate date, String fileName) {
        if (date == null || fileName == null || !fileName.endsWith(".csv")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID);
        }
        return "export/stats/" + date.format(DateTimeFormatter.BASIC_ISO_DATE) + "/" + segment(fileName);
    }

    /** 校验桶内相对路径，阻止绝对路径、空段、路径穿越和控制字符。 */
    public static String validateKey(String key) {
        if (key == null || key.isBlank() || key.length() > 1024) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "对象路径不合法");
        }
        for (String part : key.split("/", -1)) {
            segment(part);
        }
        return key;
    }

    /** 单路径段采用白名单，避免平台相关的路径解释差异。 */
    private static String segment(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,254}") || value.contains("..")) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "对象路径参数不合法");
        }
        return value;
    }
}
