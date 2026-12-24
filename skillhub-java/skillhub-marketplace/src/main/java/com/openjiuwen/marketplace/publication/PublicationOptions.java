package com.openjiuwen.marketplace.publication;

import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/** multipart发布选项；包名、版本号和类型由ZIP校验结果提供，不接收客户端发布者ID。 */
@Getter
@Setter
public class PublicationOptions extends DraftOptions {
    /** 提交已保存草稿时与assetId一起传入，复用原包和文件清单；此时不再上传file。 */
    @Size(min = 1, max = 50)
    private String versionId;

    /** 可选启用的审核流程；省略时仍需固定内置扫描。 */
    @Size(min = 1, max = 50)
    private String flowId;
}
