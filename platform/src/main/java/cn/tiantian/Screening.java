package cn.tiantian;

import com.bstek.urule.model.library.Datatype;
import com.bstek.urule.model.rule.Op;
import com.bstek.urule.runtime.assertor.*;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

@Configuration
class RuleConfig {
    @Bean GreaterThenAssertor greater() { return new GreaterThenAssertor(); }
    @Bean EqualsAssertor equal() { return new EqualsAssertor(); }
    @Bean AssertorEvaluator evaluator() { return new AssertorEvaluator(); }
    @Bean ToolCallbackProvider tools(Screening screening) {
        return MethodToolCallbackProvider.builder().toolObjects(screening).build();
    }
}

@Component
public class Screening {
    private final AssertorEvaluator rules;
    Screening(AssertorEvaluator rules) { this.rules = rules; }

    @Tool(description="使用虚构年龄和住院标记进行演示初筛，返回初筛结果")
    public String screen(int age, boolean admitted) {
        if (age < 18 || age > 60) return "超出演示年龄范围";
        if (rules.evaluate(age, 55, Datatype.Integer, Op.GreaterThen)
            || rules.evaluate(admitted, true, Datatype.Boolean, Op.Equals))
            return "转人工复核";
        return "演示初筛通过";
    }
}
