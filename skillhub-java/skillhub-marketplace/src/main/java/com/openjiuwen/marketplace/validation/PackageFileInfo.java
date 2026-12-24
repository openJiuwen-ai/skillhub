package com.openjiuwen.marketplace.validation;

/**
 * 包内单文件信息，不含文件正文。
 * @param path 相对外层包根的文件路径
 * @param fileSize 实际解压后的文件字节数
 * @param fileSha256 文件实际内容 SHA-256
 * @param contentType 按扩展名提供的 MIME 提示，不用于安全判断
 * @param isIcon 是否为外层可选 icon.png
 */
public record PackageFileInfo(String path, long fileSize, String fileSha256, String contentType, boolean isIcon) { }
