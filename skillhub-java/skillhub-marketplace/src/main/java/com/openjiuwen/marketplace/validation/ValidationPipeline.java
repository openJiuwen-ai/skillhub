package com.openjiuwen.marketplace.validation;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.io.InputStream;

/**
 * 上传校验入口：委托公共 {@link PackageInspectionEngine} 执行包检查，保持上传/草稿/Git 导入的既有行为。
 */
@Service
@EnableConfigurationProperties(PackageValidationProperties.class)
public class ValidationPipeline {
    private final PackageInspectionEngine engine;

    /**
     * Spring 注入公共检查引擎，与审核内置扫描复用同一实例。
     *
     * @param engine 公共资产包检查引擎
     */
    @Autowired
    public ValidationPipeline(PackageInspectionEngine engine) {
        this.engine = engine;
    }

    /**
     * 兼容测试和业务直连构造，按相同规则创建独立检查引擎。
     *
     * @param limits 包校验资源限制
     * @param rules  六类资产专属规则
     */
    public ValidationPipeline(PackageValidationProperties limits, AssetPackageRules rules) {
        this(new PackageInspectionEngine(limits, rules));
    }

    /**
     * 校验完整 ZIP，调用方负责关闭输入流和返回句柄。
     * @param input 完整包输入流，不允许只上传 manifest 或文件夹
     * @param filename 原文件名，必须以 .zip 结尾
     * @param context 业务层提供的可信身份与预期标识，不从包内 author 推导发布者
     * @return 可读取文件的已校验包，消费完成后必须关闭
     */
    public ValidatedPackage validate(InputStream input, String filename, PackageValidationContext context) {
        return engine.validate(input, filename, context);
    }
}
