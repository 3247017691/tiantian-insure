package cn.tiantian.insurance;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
class PricingStrategyRegistry {
    private final Map<String, PricingStrategy> byKind = new HashMap<>();

    PricingStrategyRegistry(List<PricingStrategy> strategies) {
        for (PricingStrategy strategy : strategies) {
            for (String kind : strategy.kinds()) {
                PricingStrategy previous = byKind.put(kind, strategy);
                if (previous != null) {
                    throw new IllegalStateException("险种分类 " + kind + " 重复注册试算策略");
                }
            }
        }
    }

    PricingStrategy route(String kind) {
        PricingStrategy strategy = byKind.get(kind);
        if (strategy == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "暂不支持的险种分类: " + kind);
        }
        return strategy;
    }
}
