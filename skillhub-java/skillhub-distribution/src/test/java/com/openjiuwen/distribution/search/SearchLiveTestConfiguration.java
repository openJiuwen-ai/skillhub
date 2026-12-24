package com.openjiuwen.distribution.search;

import com.openjiuwen.distribution.search.config.SearchProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;

/** 真实联调只加载启动模块配置，不启动MySQL、Redis、Web或其他业务Bean。 */
public final class SearchLiveTestConfiguration {
    /** 工具类禁止实例化。 */
    private SearchLiveTestConfiguration() { }

    /** 从当前工作目录向上定位工程，兼容IDEA模块运行及Maven Reactor运行。 */
    public static SearchProperties load() {
        Path directory = Path.of("").toAbsolutePath().normalize();
        while (directory != null) {
            Path resources = directory.resolve("skillhub-starter/src/main/resources");
            if (Files.isRegularFile(resources.resolve("application.yml"))) return load(resources, new StandardEnvironment());
            directory = directory.getParent();
        }
        throw new IllegalStateException("找不到skillhub-starter配置目录，请将测试工作目录设为项目根目录或模块目录");
    }

    /** 复用Boot ConfigData解析profile和占位符，系统属性/环境变量按正常优先级覆盖YAML。 */
    static SearchProperties load(Path resources, ConfigurableEnvironment environment) {
        try (var context = new GenericApplicationContext()) {
            context.setEnvironment(environment);
            TestPropertyValues.of("spring.config.location=" + resources.toAbsolutePath().normalize().toUri()).applyTo(environment);
            new ConfigDataApplicationContextInitializer().initialize(context);
            return Binder.get(context.getEnvironment()).bind("skillhub.search", SearchProperties.class).orElseGet(SearchProperties::new);
        }
    }
}
