package cn.tiantian.common.domain;

import java.math.BigDecimal;

/** 理财储蓄类产品按保单年度生成的给付计划行。 */
public record BenefitScheduleYear(
        int year,
        BigDecimal premiumPaid,
        BigDecimal accumulatedValue,
        BigDecimal maturityBenefit) {}
