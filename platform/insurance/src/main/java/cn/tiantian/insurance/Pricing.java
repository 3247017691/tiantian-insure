package cn.tiantian.insurance;

import cn.tiantian.common.domain.QuoteParameters;
import cn.tiantian.common.domain.QuoteRequest;
import cn.tiantian.common.domain.QuoteResponse;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.util.List;
import org.springframework.stereotype.Service;

/** 四步试算流水线：策略路由 → 参数预处理 → 系数预处理 → 保费/给付计算。 */
@Service
class Pricing {
    private final CatalogRepository catalog;
    private final PricingStrategyRegistry strategies;
    private final ParameterPreprocessor parameters;
    private final FactorPreprocessor factors;

    Pricing(
            CatalogRepository catalog,
            PricingStrategyRegistry strategies,
            ParameterPreprocessor parameters,
            FactorPreprocessor factors) {
        this.catalog = catalog;
        this.strategies = strategies;
        this.parameters = parameters;
        this.factors = factors;
    }

    QuoteResponse quote(QuoteRequest input) {
        if (input == null) throw new ApiException(ErrorCode.BAD_REQUEST, "试算请求不能为空");
        if (input.product() == null || input.product().isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "请选择产品");
        }
        ProductRecord product = catalog.findProduct(input.product()).orElse(null);
        if (product == null || !product.enabled()) {
            throw new ApiException(ErrorCode.NOT_FOUND, "产品不存在或已下架");
        }

        // 第 1 步：按险种分类路由到保障类或理财储蓄类处理器。
        PricingStrategy strategy = strategies.route(product.kind());
        // 第 2 步：参数预处理，校验方案启用状态、年龄、金额、职业与期间组合。
        PlanRecord plan = parameters.resolvePlan(product, input);
        QuoteParameters params = parameters.preprocess(plan, input);
        List<CoverageRecord> coverages = catalog.listCoverages(plan.id());
        // 第 3 步：系数预处理，查表并累乘多维试算因子。
        FactorPreprocessor.Result factorResult = factors.preprocess(plan, params);
        // 第 4 步：由策略处理器完成 BigDecimal 保费或年度给付计划计算。
        return strategy.calculate(new PricingContext(
                product, plan, params, coverages, factorResult.details(), factorResult.totalFactor()));
    }
}
