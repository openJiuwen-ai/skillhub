package com.openjiuwen.marketplace.files;

import com.openjiuwen.marketplace.validation.PackageFileInfo;
import java.util.List;

/**
 * 指定版本的包内文件清单，不包含文件内容、数据库实体或对象存储Key。
 * @param assetId 资产ID
 * @param versionId 指定版本ID，不回退到其他版本
 * @param files 按路径稳定排序的文件元数据，没有记录时为空列表
 */
public record VersionFilesResponse(String assetId, String versionId, List<PackageFileInfo> files) {
    /** 防御性复制，保护已经完成的只读查询结果。 */
    public VersionFilesResponse { files = List.copyOf(files); }
}
