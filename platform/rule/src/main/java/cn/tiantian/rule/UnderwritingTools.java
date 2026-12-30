package cn.tiantian.rule;

import java.util.List;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** 通过 MCP 暴露的核保范围查询与核保评估工具。 */
@Component
public class UnderwritingTools {
    private final UnderwritingService underwriting;

    UnderwritingTools(UnderwritingService underwriting) {
        this.underwriting = underwriting;
    }

    @Tool(name = "underwrite_scope", description = "查询产品核保范围：年龄与职业等级硬边界、高龄复核阈值和禁忌疾病清单")
    public UnderwritingScopeView underwriteScope(
            @ToolParam(description = "产品标识，如 harbor、peak、grove、breeze、tide、pine") String productId) {
        return underwriting.scope(productId);
    }

    @Tool(
            name = "underwrite_evaluate",
            description = "按产品核保范围执行 URule 推理并持久化核保结论，返回核保记录与命中规则说明")
    public UnderwritingRecord underwriteEvaluate(
            @ToolParam(description = "访客标识（UUID）") String visitorId,
            @ToolParam(description = "产品标识，如 harbor、peak、grove、breeze、tide、pine") String productId,
            @ToolParam(description = "核保年龄（周岁，0-120）") Integer age,
            @ToolParam(description = "职业等级（1-4）") Integer occupationClass,
            @ToolParam(description = "既往住院史，true 表示住过院") Boolean admitted,
            @ToolParam(description = "已确认的禁忌疾病名称列表，可为空数组", required = false)
                    List<String> diseases) {
        return underwriting.evaluate(new UnderwritingService.EvaluateCommand(
                visitorId, productId, age, occupationClass, admitted, diseases));
    }
}
