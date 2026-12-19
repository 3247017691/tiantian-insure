package cn.tiantian.insurance;

import cn.tiantian.common.dispatch.OrderDispatcher;
import java.util.Objects;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 全栈模式：投保单号投递到 RabbitMQ 投保队列，进入 PENDING 后投递延迟关单消息。 */
@Component
@Profile("full")
class RabbitOrderDispatcher implements OrderDispatcher {
    private final RabbitTemplate rabbit;

    RabbitOrderDispatcher(RabbitTemplate rabbit) {
        this.rabbit = Objects.requireNonNull(rabbit, "rabbit");
    }

    @Override
    public void dispatch(String orderId) {
        rabbit.convertAndSend(RabbitConfig.APPLY_EXCHANGE, RabbitConfig.APPLY_KEY, orderId);
    }

    @Override
    public void scheduleClose(String orderId) {
        rabbit.convertAndSend(
                RabbitConfig.CLOSE_DELAY_EXCHANGE, RabbitConfig.CLOSE_DELAY_KEY, orderId);
    }
}
