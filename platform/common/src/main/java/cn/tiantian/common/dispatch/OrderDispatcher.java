package cn.tiantian.common.dispatch;

/** 将待受理投保单号投递给异步受理通道的薄抽象。 */
@FunctionalInterface
public interface OrderDispatcher {
    void dispatch(String orderId);
}
