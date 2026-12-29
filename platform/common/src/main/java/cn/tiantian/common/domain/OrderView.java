package cn.tiantian.common.domain;

import java.math.BigDecimal;

/** 投保单与保单视图；保留旧版字段并附带提交时固化的不可变计价快照。 */
public record OrderView(
        String id,
        String title,
        OrderState state,
        BigDecimal premium,
        long expires,
        String policy,
        PricingSnapshot snapshot) {
    /** 旧版六字段视图兼容构造器。 */
    public OrderView(String id, String title, OrderState state, BigDecimal premium, long expires, String policy) {
        this(id, title, state, premium, expires, policy, null);
    }
}
