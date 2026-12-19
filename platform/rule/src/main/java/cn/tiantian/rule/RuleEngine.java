package cn.tiantian.rule;

import com.bstek.urule.model.rule.RuleInfo;
import com.bstek.urule.runtime.KnowledgePackage;
import com.bstek.urule.runtime.KnowledgeSession;
import com.bstek.urule.runtime.KnowledgeSessionFactory;
import com.bstek.urule.runtime.response.RuleExecutionResponse;
import com.bstek.urule.runtime.service.KnowledgeService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** 加载并缓存 URule 知识包，按输入事实执行规则会话并返回命中规则与输出变量。 */
@Component
class RuleEngine {
    static final String SCREEN_ASSET = "classpath:rules/screen.rs.xml";

    record Outcome(List<String> firedRules, String decision, String reason) {}

    private final KnowledgeService knowledgeService;
    private final ConcurrentHashMap<String, KnowledgePackage> packages = new ConcurrentHashMap<>();

    RuleEngine(KnowledgeService knowledgeService, UnderwritingScopes scopes) {
        this.knowledgeService = knowledgeService;
        packageFor(SCREEN_ASSET);
        for (String productId : scopes.productIds()) {
            packageFor(productAsset(productId));
        }
    }

    static String productAsset(String productId) {
        return "classpath:rules/underwriting-" + productId + ".rs.xml";
    }

    Outcome evaluate(String asset, Map<String, Object> facts) {
        KnowledgePackage knowledge = packageFor(asset);
        KnowledgeSession session = KnowledgeSessionFactory.newKnowledgeSession(knowledge);
        RuleExecutionResponse response = session.fireRules(new LinkedHashMap<>(facts));
        List<String> fired = new ArrayList<>();
        if (response != null && response.getFiredRules() != null) {
            for (RuleInfo rule : response.getFiredRules()) fired.add(rule.getName());
        }
        Map<String, Object> output = session.getParameters();
        return new Outcome(List.copyOf(fired), text(output.get("decision")), text(output.get("reason")));
    }

    private KnowledgePackage packageFor(String asset) {
        return packages.computeIfAbsent(asset, key -> {
            try {
                return knowledgeService.getKnowledge(key);
            } catch (IOException e) {
                throw new IllegalStateException("无法加载核保规则资产: " + key, e);
            }
        });
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
