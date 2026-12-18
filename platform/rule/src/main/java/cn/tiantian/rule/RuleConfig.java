package cn.tiantian.rule;

import com.bstek.urule.runtime.assertor.AssertorEvaluator;
import com.bstek.urule.runtime.assertor.EqualsAssertor;
import com.bstek.urule.runtime.assertor.GreaterThenAssertor;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RuleConfig {
    @Bean
    GreaterThenAssertor greater() {
        return new GreaterThenAssertor();
    }

    @Bean
    EqualsAssertor equal() {
        return new EqualsAssertor();
    }

    @Bean
    AssertorEvaluator evaluator() {
        return new AssertorEvaluator();
    }

    @Bean
    ToolCallbackProvider tools(Screening screening) {
        return MethodToolCallbackProvider.builder().toolObjects(screening).build();
    }
}
