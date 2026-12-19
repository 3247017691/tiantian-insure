package cn.tiantian.rule;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportResource;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.Ordered;

@Configuration
@ImportResource("classpath:rule-engine-context.xml")
class RuleConfig {
    /**
     * URule 的 XML 上下文注册了旧版 PropertyPlaceholderConfigurer，并会把含默认值的
     * ${...} 占位符按自己的空属性表提前解析为空（例如 Nacos 服务名）。这里让基于
     * Environment 的解析器优先执行，未解析的 URule 属性留给后者继续处理。
     */
    @Bean
    static PropertySourcesPlaceholderConfigurer propertySourcesPlaceholderConfigurer() {
        var configurer = new PropertySourcesPlaceholderConfigurer();
        configurer.setOrder(Ordered.HIGHEST_PRECEDENCE);
        configurer.setIgnoreUnresolvablePlaceholders(true);
        return configurer;
    }

    @Bean
    ToolCallbackProvider tools(Screening screening, UnderwritingTools underwritingTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(screening, underwritingTools)
                .build();
    }
}
