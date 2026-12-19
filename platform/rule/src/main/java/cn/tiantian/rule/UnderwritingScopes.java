package cn.tiantian.rule;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 加载各产品声明式核保范围，供范围查询工具与规则资产校验使用。 */
@Component
class UnderwritingScopes {
    private static final String SOURCE = "rules/underwriting-scopes.json";

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Scope(
            String productId,
            int ageMin,
            int ageMax,
            int reviewAge,
            int occupationMax,
            List<String> tabooDiseases) {
        Scope {
            tabooDiseases = tabooDiseases == null ? List.of() : List.copyOf(tabooDiseases);
            if (productId == null || !productId.matches("[a-z0-9-]{1,40}")) {
                throw new IllegalStateException("核保范围产品标识不合法: " + productId);
            }
            if (ageMin > ageMax || reviewAge < ageMin || reviewAge > ageMax) {
                throw new IllegalStateException("核保范围年龄阈值不合法: " + productId);
            }
            if (occupationMax < 1 || occupationMax > 4) {
                throw new IllegalStateException("核保范围职业等级上限不合法: " + productId);
            }
            if (tabooDiseases.size() < 5 || tabooDiseases.size() > 7) {
                throw new IllegalStateException("禁忌疾病清单必须为 5-7 项: " + productId);
            }
            if (new LinkedHashSet<>(tabooDiseases).size() != tabooDiseases.size()) {
                throw new IllegalStateException("禁忌疾病清单存在重复项: " + productId);
            }
        }
    }

    private final Map<String, Scope> byProduct;

    UnderwritingScopes(ObjectMapper json) {
        try (InputStream in = new ClassPathResource(SOURCE).getInputStream()) {
            List<Scope> loaded = json.readValue(in, new TypeReference<List<Scope>>() {});
            Map<String, Scope> map = new LinkedHashMap<>();
            for (Scope scope : loaded) {
                if (map.putIfAbsent(scope.productId(), scope) != null) {
                    throw new IllegalStateException("核保范围存在重复产品: " + scope.productId());
                }
            }
            if (map.isEmpty()) throw new IllegalStateException("未配置任何核保范围");
            this.byProduct = Map.copyOf(map);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取核保范围配置: " + SOURCE, e);
        }
    }

    boolean has(String productId) {
        return byProduct.containsKey(productId);
    }

    Scope require(String productId) {
        Scope scope = byProduct.get(productId);
        if (scope == null) {
            throw new ApiException(ErrorCode.NOT_FOUND, "产品未配置核保范围: " + productId);
        }
        return scope;
    }

    Set<String> productIds() {
        return byProduct.keySet();
    }
}
