package cn.tiantian.insurance;

import cn.tiantian.common.domain.FactorDetail;
import cn.tiantian.common.domain.QuoteParameters;
import cn.tiantian.common.domain.QuoteResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Set;

/** 试算策略扩展点：登记支持的险种分类并实现第 4 步计算，新增险种分类无需修改主流程。 */
interface PricingStrategy {
    Set<String> kinds();

    String category();

    QuoteResponse calculate(PricingContext context);

    static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}

record PricingContext(
        ProductRecord product,
        PlanRecord plan,
        QuoteParameters params,
        List<CoverageRecord> coverages,
        List<FactorDetail> factors,
        BigDecimal totalFactor) {}
