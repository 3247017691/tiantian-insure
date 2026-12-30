package cn.tiantian.common.domain;

import java.math.BigDecimal;
import java.util.List;

/** 四步试算结果；保留旧版 name/premium/maturity 字段并扩展可解释明细。 */
public record QuoteResponse(
        String productId,
        String name,
        String planId,
        String planName,
        String kind,
        String strategy,
        BigDecimal premium,
        BigDecimal maturity,
        BigDecimal rate,
        int waitDays,
        BigDecimal deductible,
        BigDecimal totalFactor,
        QuoteParameters params,
        List<FactorDetail> factors,
        List<CoverageSummary> coverages,
        List<BenefitScheduleYear> benefitSchedule) {
    public QuoteResponse {
        factors = factors == null ? List.of() : List.copyOf(factors);
        coverages = coverages == null ? List.of() : List.copyOf(coverages);
        benefitSchedule = benefitSchedule == null ? List.of() : List.copyOf(benefitSchedule);
    }

    /** 旧版三字段响应的兼容构造器。 */
    public QuoteResponse(String name, BigDecimal premium, BigDecimal maturity) {
        this(null, name, null, null, null, null, premium, maturity, null, 0, null, null, null,
                List.of(), List.of(), List.of());
    }
}
