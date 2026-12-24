package com.openjiuwen.governance.job;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 草稿清理开关、每日时间及有界批量；保留期固定30天，不允许配置缩短。 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "skillhub.draft-cleanup")
public class DraftCleanupProperties {
    /** 默认开启，环境YAML保持一致，可通过环境变量显式关闭。 */
    private boolean enabled = true;
    /** 北京时间每日03:30执行，使用Spring六段cron。 */
    @NotBlank
    private String cron = "0 30 3 * * *";
    /** 每批候选数量，范围1至100，避免无界加载。 */
    @Min(1)
    @Max(100)
    private int batchSize = 100;
}
