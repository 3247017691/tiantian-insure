package cn.tiantian.insurance;

import cn.tiantian.common.domain.BenefitScheduleYear;
import cn.tiantian.common.domain.CoverageSummary;
import cn.tiantian.common.domain.ProductKind;
import cn.tiantian.common.domain.QuoteResponse;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 理财储蓄类处理器：按年循环生成交费、复利累计现金价值与期满给付计划。 */
@Component
class SavingsPricingStrategy implements PricingStrategy {
    @Override
    public Set<String> kinds() {
        return Set.of(ProductKind.ANNUITY.name(), ProductKind.PENSION.name());
    }

    @Override
    public String category() {
        return ProductKind.CATEGORY_SAVINGS;
    }

    @Override
    public QuoteResponse calculate(PricingContext context) {
        BigDecimal amount = BigDecimal.valueOf(context.params().amount());
        BigDecimal annualPremium = PricingStrategy.money(amount.multiply(context.totalFactor()));
        BigDecimal growth = BigDecimal.ONE.add(context.plan().rate());
        int years = context.params().coveragePeriod();
        BigDecimal value = BigDecimal.ZERO;
        List<BenefitScheduleYear> schedule = new ArrayList<>();
        for (int year = 1; year <= years; year++) {
            value = PricingStrategy.money(value.add(annualPremium).multiply(growth));
            schedule.add(new BenefitScheduleYear(
                    year,
                    annualPremium,
                    value,
                    year == years ? value : PricingStrategy.money(BigDecimal.ZERO)));
        }
        BigDecimal maturity = PricingStrategy.money(value);
        List<CoverageSummary> coverages = context.coverages().stream()
                .map(c -> new CoverageSummary(
                        c.id(),
                        c.name(),
                        c.description(),
                        c.benefitRatio(),
                        PricingStrategy.money(maturity.multiply(c.benefitRatio())),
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
                annualPremium,
                maturity,
                context.plan().rate(),
                context.plan().waitDays(),
                context.plan().deductible(),
                context.totalFactor(),
                context.params(),
                context.factors(),
                coverages,
                schedule);
    }
}
