package com.openjiuwen.marketplace.publication;

import com.openjiuwen.common.enums.Visibility;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/** ZIP保存的共用基础选项；草稿专用标签在DraftSaveOptions中，发布标签仍由ZIP提供。 */
@Getter
@Setter
public class DraftOptions {
    /** 首次保存不传；继续保存未送审草稿资产或为已发布资产直接送审新版本时填写。 */
    @Size(min = 1, max = 50)
    private String assetId;
    /** 首次创建默认public；已有资产不能通过保存版本改变可见性。 */
    private Visibility visibility;
    /** 首次创建可选真实分类ID；已有资产不能通过保存版本改变分类。 */
    @Size(min = 1, max = 50)
    private String categoryId;
    /** 本版本变更说明。 */
    @Size(max = 10000)
    private String changelog;
}
