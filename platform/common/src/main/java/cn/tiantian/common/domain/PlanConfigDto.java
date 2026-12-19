package cn.tiantian.common.domain;

import java.math.BigDecimal;
import java.util.List;

/** 运营新增或修改保障方案的请求；更新时未提供的字段沿用现有配置。 */
public record PlanConfigDto(
        String id,
        String productId,
        String name,
        Boolean enabled,
        BigDecimal rate,
        Integer waitDays,
        BigDecimal deductible,
        Integer amountMin,
        Integer amountMax,
        Integer amountStep,
        Integer ageMin,
        Integer ageMax,
        Integer occupationMax,
        Integer highRiskOccupation,
        Integer highRiskAmountCap,
        List<ProductDetailDto.PeriodOptionDto> periodOptions,
        List<ProductDetailDto.CoverageDto> coverages) {}
