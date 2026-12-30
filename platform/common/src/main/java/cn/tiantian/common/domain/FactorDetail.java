package cn.tiantian.common.domain;

import java.math.BigDecimal;

/** 系数预处理阶段命中的单维试算因子明细。 */
public record FactorDetail(
        String dimension,
        String dimensionLabel,
        String value,
        String displayValue,
        BigDecimal multiplier) {}
