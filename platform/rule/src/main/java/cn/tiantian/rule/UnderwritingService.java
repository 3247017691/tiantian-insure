package cn.tiantian.rule;

import cn.tiantian.common.domain.UnderwritingDecision;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 核保规则服务业务编排：产品目录校验、核保范围查询、URule 评估与记录持久化。 */
@Service
class UnderwritingService {
    record EvaluateCommand(
            String visitorId,
            String productId,
            Integer age,
            Integer occupationClass,
            Boolean admitted,
            List<String> diseases) {}

    private final UnderwritingScopes scopes;
    private final ProductCatalogClient catalog;
    private final RuleEngine engine;
    private final UnderwritingRepository repository;
    private final long ttlMillis;

    UnderwritingService(
            UnderwritingScopes scopes,
            ProductCatalogClient catalog,
            RuleEngine engine,
            UnderwritingRepository repository,
            @Value("${app.underwriting.ttl}") long ttlSeconds) {
        if (ttlSeconds <= 0) {
            throw new IllegalStateException("app.underwriting.ttl 必须为正数");
        }
        this.scopes = scopes;
        this.catalog = catalog;
        this.engine = engine;
        this.repository = repository;
        this.ttlMillis = ttlSeconds * 1000L;
    }

    UnderwritingScopeView scope(String productId) {
        ProductCatalogClient.ProductSummary product = catalog.requireEnabledProduct(productId);
        UnderwritingScopes.Scope scope = scopes.require(productId);
        return new UnderwritingScopeView(
                scope.productId(),
                product.name(),
                scope.ageMin(),
                scope.ageMax(),
                scope.reviewAge(),
                scope.occupationMax(),
                scope.tabooDiseases());
    }

    UnderwritingRecord evaluate(EvaluateCommand command) {
        String visitorId = requireVisitorId(command.visitorId());
        String productId = requireProductId(command.productId());
        if (command.age() == null || command.age() < 0 || command.age() > 120) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "年龄不能为空且必须在 0-120 之间");
        }
        if (command.occupationClass() == null || command.occupationClass() < 1 || command.occupationClass() > 4) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "职业等级不能为空且必须在 1-4 之间");
        }
        if (command.admitted() == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "既往住院史不能为空");
        }
        List<String> diseases = cleanDiseases(command.diseases());

        ProductCatalogClient.ProductSummary product = catalog.requireEnabledProduct(productId);
        UnderwritingScopes.Scope scope = scopes.require(productId);
        if (!scope.productId().equals(productId)) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "产品核保范围与产品标识不一致: " + productId);
        }

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("productId", productId);
        facts.put("age", command.age());
        facts.put("occupationClass", command.occupationClass());
        facts.put("admitted", command.admitted());
        facts.put("diseasesText", normalizeDiseases(diseases));
        RuleEngine.Outcome outcome = engine.evaluate(RuleEngine.productAsset(productId), facts);
        UnderwritingDecision decision = UnderwritingDecision.parse(outcome.decision())
                .orElseThrow(() -> new IllegalStateException("核保规则未给出有效结论: " + outcome.decision()));
        if (outcome.reason() == null || outcome.reason().isBlank() || outcome.firedRules().isEmpty()) {
            throw new IllegalStateException("核保规则缺少命中说明");
        }

        long createdAt = System.currentTimeMillis();
        UnderwritingRecord record = new UnderwritingRecord(
                UUID.randomUUID().toString(),
                visitorId,
                productId,
                command.age(),
                command.occupationClass(),
                command.admitted(),
                diseases,
                decision.name(),
                outcome.firedRules(),
                outcome.reason(),
                createdAt,
                createdAt + ttlMillis);
        repository.insert(record);
        return record;
    }

    UnderwritingRecord find(String underwritingId) {
        if (underwritingId == null || underwritingId.isBlank()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "核保记录不存在");
        }
        return repository.find(underwritingId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "核保记录不存在"));
    }

    private static String requireVisitorId(String visitorId) {
        if (visitorId == null || visitorId.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "访客标识不能为空");
        }
        try {
            return UUID.fromString(visitorId.trim()).toString();
        } catch (IllegalArgumentException invalid) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "访客标识必须为有效的 UUID");
        }
    }

    private static String requireProductId(String productId) {
        if (productId == null || productId.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "产品标识不能为空");
        }
        if (!productId.matches("[a-z0-9-]{1,40}")) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "产品标识格式不正确");
        }
        return productId;
    }

    private static List<String> cleanDiseases(List<String> diseases) {
        if (diseases == null || diseases.isEmpty()) return List.of();
        LinkedHashSet<String> cleaned = new LinkedHashSet<>();
        for (String raw : diseases) {
            if (raw == null) continue;
            String disease = raw.trim();
            if (disease.isEmpty()) continue;
            if (disease.length() > 40 || disease.contains("|")) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "疾病名称格式不正确: " + raw);
            }
            cleaned.add(disease);
        }
        return List.copyOf(cleaned);
    }

    private static String normalizeDiseases(List<String> diseases) {
        if (diseases.isEmpty()) return "";
        return "|" + String.join("|", diseases) + "|";
    }
}
