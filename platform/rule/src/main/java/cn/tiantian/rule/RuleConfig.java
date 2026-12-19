package cn.tiantian.rule;

import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportResource;

@Configuration
@ImportResource("classpath:rule-engine-context.xml")
class RuleConfig {
    @Bean
    ToolCallbackProvider tools(Screening screening, UnderwritingTools underwritingTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(screening, underwritingTools)
                .build();
    }
}
