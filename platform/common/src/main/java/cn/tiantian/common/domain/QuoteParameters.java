package cn.tiantian.common.domain;

/** 参数预处理后得到的有效试算参数，供结果展示与后续锁价快照复用。 */
public record QuoteParameters(
        String product,
        String planId,
        int age,
        String gender,
        int occupationClass,
        boolean socialInsurance,
        int coveragePeriod,
        int paymentPeriod,
        int amount) {}
