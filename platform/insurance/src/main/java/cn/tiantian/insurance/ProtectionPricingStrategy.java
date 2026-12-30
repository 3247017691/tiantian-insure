package cn.tiantian.insurance;

import cn.tiantian.common.domain.CoverageSummary;
import cn.tiantian.common.domain.ProductKind;
import cn.tiantian.common.domain.QuoteResponse;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 保障类处理器：年交保费 = 保额 × 方案基础费率 × 累乘因子，并输出分项责任摘要。 */
@Component
class ProtectionPricingStrategy implements PricingStrategy {
    @Override
    public Set<String> kinds() {
        return Set.of(
                ProductKind.HEALTH.name(),
                ProductKind.CRITICAL_ILLNESS.name(),
                ProductKind.LIFE.name(),
                ProductKind.ACCIDENT.name());
    }

    @Override
    public String category() {
        return ProductKind.CATEGORY_PROTECTION;
    }

    @Override
    public QuoteResponse calculate(PricingContext context) {
        BigDecimal amount = BigDecimal.valueOf(context.params().amount());
        BigDecimal premium = PricingStrategy.money(
                amount.multiply(context.plan().rate()).multiply(context.totalFactor()));
        List<CoverageSummary> coverages = context.coverages().stream()
                .map(c -> new CoverageSummary(
                        c.id(),
                        c.name(),
                        c.description(),
                        c.benefitRatio(),
                        PricingStrategy.money(amount.multiply(c.benefitRatio())),
                        context.plan().waitDays(),
                        context.plan().deductible()))
                .toList();
        return new QuoteResponse(
                context.product().id(),
                context.product().name(),
                context.plan().id(),
                context.plan().name(),
                context.product().kind(),
                category(),
                premium,
                null,
                context.plan().rate(),
                context.plan().waitDays(),
                context.plan().deductible(),
                context.totalFactor(),
                context.params(),
                context.factors(),
                coverages,
                List.of());
    }
}
