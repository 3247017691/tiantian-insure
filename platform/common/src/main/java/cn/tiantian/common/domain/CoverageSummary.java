package cn.tiantian.common.domain;

import java.math.BigDecimal;

/** 试算结果中的分项保障责任摘要。 */
public record CoverageSummary(
        String coverageId,
        String name,
        String description,
        BigDecimal benefitRatio,
        BigDecimal benefitAmount,
        int waitDays,
        BigDecimal deductible) {}
