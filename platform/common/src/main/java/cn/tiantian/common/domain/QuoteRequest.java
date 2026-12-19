package cn.tiantian.common.domain;

/** 试算与投保请求；planId 与多维因子可省略，省略时使用方案默认值以兼容旧版三字段请求。 */
public record QuoteRequest(
        String product,
        String planId,
        Integer age,
        String gender,
        Integer occupationClass,
        Boolean socialInsurance,
        Integer coveragePeriod,
        Integer paymentPeriod,
        Integer amount,
        String underwritingId) {

    /** 旧版三字段请求的兼容构造器。 */
    public QuoteRequest(String product, int age, int amount) {
        this(product, null, age, "MALE", 1, true, null, null, amount, null);
    }

    /** 不含核保结论编号的完整试算请求兼容构造器。 */
    public QuoteRequest(
            String product,
            String planId,
            Integer age,
            String gender,
            Integer occupationClass,
            Boolean socialInsurance,
            Integer coveragePeriod,
            Integer paymentPeriod,
            Integer amount) {
        this(product, planId, age, gender, occupationClass, socialInsurance,
                coveragePeriod, paymentPeriod, amount, null);
    }

    public QuoteRequest withUnderwritingId(String id) {
        return new QuoteRequest(product, planId, age, gender, occupationClass, socialInsurance,
                coveragePeriod, paymentPeriod, amount, id);
    }
}
