package cn.tiantian.common.domain;

import java.math.BigDecimal;
import java.util.List;

/** 投保单提交时刻固化的不可变计价快照，包含方案、参数、因子、保费、给付计划与核保引用。 */
public record PricingSnapshot(
        int version,
        long capturedAt,
        Product product,
        Plan plan,
        QuoteParameters params,
        List<FactorDetail> factors,
        BigDecimal totalFactor,
        BigDecimal premium,
        BigDecimal maturity,
        List<CoverageSummary> coverages,
        List<BenefitScheduleYear> benefitSchedule,
        UnderwritingReference underwriting) {

    public PricingSnapshot {
        factors = factors == null ? List.of() : List.copyOf(factors);
        coverages = coverages == null ? List.of() : List.copyOf(coverages);
        benefitSchedule = benefitSchedule == null ? List.of() : List.copyOf(benefitSchedule);
    }

    /** 将提交时刻的四步试算结果与核保引用固化为不可变锁价快照。 */
    public static PricingSnapshot fromQuote(
            QuoteResponse quote, UnderwritingReference underwriting, long capturedAt) {
        return new PricingSnapshot(
                1,
                capturedAt,
                new Product(
                        quote.productId(), quote.name(), quote.kind(), ProductKind.categoryOf(quote.kind())),
                new Plan(
                        quote.planId(), quote.planName(), quote.strategy(), quote.rate(),
                        quote.waitDays(), quote.deductible()),
                quote.params(),
                quote.factors(),
                quote.totalFactor(),
                quote.premium(),
                quote.maturity(),
                quote.coverages(),
                quote.benefitSchedule(),
                underwriting);
    }

    public record Product(String id, String name, String kind, String category) {}

    public record Plan(
            String id,
            String name,
            String strategy,
            BigDecimal rate,
            int waitDays,
            BigDecimal deductible) {}

    public record UnderwritingReference(
            String underwritingId,
            String visitorId,
            String productId,
            int age,
            int occupationClass,
            boolean admitted,
            List<String> diseases,
            UnderwritingDecision decision,
            List<String> matchedRules,
            String summary,
            long createdAt,
            long expiresAt) {
        public UnderwritingReference {
            diseases = diseases == null ? List.of() : List.copyOf(diseases);
            matchedRules = matchedRules == null ? List.of() : List.copyOf(matchedRules);
        }
    }
}
