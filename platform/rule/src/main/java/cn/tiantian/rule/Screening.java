package cn.tiantian.rule;

import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** 旧版演示初筛工具，判定逻辑由声明式 URule 规则资产 screen.rs.xml 执行。 */
@Component
public class Screening {
    private final RuleEngine engine;

    Screening(RuleEngine engine) {
        this.engine = engine;
    }

    @Tool(description = "使用虚构年龄和住院标记进行演示初筛，返回初筛结果")
    public String screen(
            @ToolParam(description = "虚构年龄") int age,
            @ToolParam(description = "是否住过院") boolean admitted) {
        RuleEngine.Outcome outcome = engine.evaluate(
                RuleEngine.SCREEN_ASSET, Map.of("age", age, "admitted", admitted));
        if (outcome.decision() == null || outcome.decision().isBlank()) {
            throw new IllegalStateException("演示初筛规则未给出结论");
        }
        return outcome.decision();
    }
}
