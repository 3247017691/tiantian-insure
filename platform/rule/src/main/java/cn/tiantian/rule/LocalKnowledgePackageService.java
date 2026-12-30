package cn.tiantian.rule;

import com.bstek.urule.builder.KnowledgeBase;
import com.bstek.urule.builder.KnowledgeBuilder;
import com.bstek.urule.model.rule.RuleSet;
import com.bstek.urule.parse.deserializer.RuleSetDeserializer;
import com.bstek.urule.runtime.KnowledgePackage;
import com.bstek.urule.runtime.service.KnowledgePackageService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.dom4j.DocumentException;
import org.dom4j.DocumentHelper;
import org.dom4j.Element;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

/** 从 classpath 或 file 路径加载声明式 URule 规则集并编译为知识包。 */
public class LocalKnowledgePackageService implements KnowledgePackageService {
    private final ResourceLoader resources = new DefaultResourceLoader();
    private KnowledgeBuilder knowledgeBuilder;
    private RuleSetDeserializer ruleSetDeserializer;

    @Override
    public KnowledgePackage buildKnowledgePackage(String packageInfo) throws IOException {
        String content;
        Resource resource = resources.getResource(packageInfo);
        try (InputStream in = resource.getInputStream()) {
            content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Element root;
        try {
            root = DocumentHelper.parseText(content).getRootElement();
        } catch (DocumentException invalid) {
            throw new IOException("规则资产 XML 格式不正确: " + packageInfo, invalid);
        }
        RuleSet ruleSet = ruleSetDeserializer.deserialize(root);
        KnowledgeBase base = knowledgeBuilder.buildKnowledgeBase(ruleSet);
        return base.getKnowledgePackage();
    }

    public void setKnowledgeBuilder(KnowledgeBuilder knowledgeBuilder) {
        this.knowledgeBuilder = Objects.requireNonNull(knowledgeBuilder);
    }

    public void setRuleSetDeserializer(RuleSetDeserializer ruleSetDeserializer) {
        this.ruleSetDeserializer = Objects.requireNonNull(ruleSetDeserializer);
    }
}
