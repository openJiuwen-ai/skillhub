package com.openjiuwen.marketplace.publication;

import com.openjiuwen.common.error.BizException;
import com.openjiuwen.common.error.CommonErrorCode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/** 新建未送审资产的草稿表单，显式接收标签；独立于发布表单，已发布资产更新不使用本入口。 */
@Getter
@Setter
public class DraftSaveOptions extends DraftOptions {
    /** 必传1至20个标签；单项最多64字符，不允许空白、存储分隔符和控制字符。 */
    @NotEmpty
    @Size(max = 20)
    private List<@NotBlank @Size(max = 64) @Pattern(regexp = "[^,，\\p{Cntrl}]+") String> tags;

    /**
     * 校验业务直调输入，去除首尾空白并按首次出现顺序去重，不回退到ZIP标签。
     * @return 独立且不可修改的规范化标签快照
     */
    public List<String> normalizedTags() {
        if (tags == null || tags.isEmpty() || tags.size() > 20 || tags.stream().anyMatch(tag ->
                tag == null || tag.isBlank() || tag.length() > 64 || tag.contains(",") || tag.contains("，")
                        || tag.chars().anyMatch(Character::isISOControl))) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "tags须为1至20个非空标签，每项最多64字符且不能含逗号或控制字符");
        }
        return tags.stream().map(String::strip).distinct().toList();
    }
}
