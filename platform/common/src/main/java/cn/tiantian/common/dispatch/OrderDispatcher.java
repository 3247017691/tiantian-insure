package cn.tiantian.common.dispatch;

/** 将 QUEUED 投保单号投递给异步受理通道并安排延迟关单的薄抽象。 */
@FunctionalInterface
public interface OrderDispatcher {
    void dispatch(String orderId);

    /** 投保单进入 PENDING 后安排支付期限到期关单；本地模式由定时补偿扫描兜底。 */
    default void scheduleClose(String orderId) {}
}
