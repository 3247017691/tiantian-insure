package cn.tiantian.insurance;

import java.math.BigDecimal;

/** 目录数据库行模型。 */
record ProductRecord(String id, String name, String kind, String underwritingPack, boolean enabled, int sortOrder) {}

record PlanRecord(
        String id,
        String productId,
        String name,
        boolean enabled,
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
        int sortOrder) {}

record CoverageRecord(
        String id, String planId, String name, String description, BigDecimal benefitRatio, int sortOrder) {}

record PeriodRecord(int coveragePeriod, int paymentPeriod, int sortOrder) {}

record FactorRecord(String dimension, String value, BigDecimal multiplier) {}
