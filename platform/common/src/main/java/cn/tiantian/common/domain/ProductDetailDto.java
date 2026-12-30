package cn.tiantian.common.domain;

import java.math.BigDecimal;
import java.util.List;

/** 产品聚合详情：产品下的启用保障方案、保障责任与可选试算因子范围。 */
public record ProductDetailDto(
        String id,
        String name,
        String kind,
        String category,
        String underwritingPack,
        Boolean enabled,
        List<PlanDetailDto> plans) {
    public ProductDetailDto {
        plans = plans == null ? List.of() : List.copyOf(plans);
    }

    public record PlanDetailDto(
            String id,
            String productId,
            String name,
            Boolean enabled,
            BigDecimal rate,
            int waitDays,
            BigDecimal deductible,
            int amountMin,
            int amountMax,
            int amountStep,
            int ageMin,
            int ageMax,
            int occupationMax,
            Integer highRiskOccupation,
            Integer highRiskAmountCap,
            List<PeriodOptionDto> periodOptions,
            List<CoverageDto> coverages,
            List<FactorDto> factors) {
        public PlanDetailDto {
            periodOptions = periodOptions == null ? List.of() : List.copyOf(periodOptions);
            coverages = coverages == null ? List.of() : List.copyOf(coverages);
            factors = factors == null ? List.of() : List.copyOf(factors);
        }
    }

    public record PeriodOptionDto(int coveragePeriod, int paymentPeriod) {}

    public record CoverageDto(
            String id, String name, String description, BigDecimal benefitRatio) {}

    public record FactorDto(
            String dimension, String value, String label, BigDecimal multiplier) {}
}
