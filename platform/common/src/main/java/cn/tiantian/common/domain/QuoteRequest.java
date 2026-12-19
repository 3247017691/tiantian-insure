package cn.tiantian.common.domain;

/** 试算请求；planId 与多维因子可省略，省略时使用方案默认值以兼容旧版三字段请求。 */
public record QuoteRequest(
        String product,
        String planId,
        Integer age,
        String gender,
        Integer occupationClass,
        Boolean socialInsurance,
        Integer coveragePeriod,
        Integer paymentPeriod,
        Integer amount) {
    public QuoteRequest(String product, int age, int amount) {
        this(product, null, age, "MALE", 1, true, null, null, amount);
    }
}
