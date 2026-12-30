package cn.tiantian.insurance;

import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 全栈模式消费者：投保队列异步受理；死信关单队列按状态与到期时间条件关单。 */
@Component
@Profile("full")
class RabbitReceivers {
    private final Orders orders;

    RabbitReceivers(Orders orders) {
        this.orders = orders;
    }

    @RabbitListener(queues = RabbitConfig.APPLY_QUEUE)
    public void receive(String orderId) {
        orders.accept(orderId);
    }

    @RabbitListener(queues = RabbitConfig.CLOSE_QUEUE)
    public void close(String orderId) {
        orders.closeIfPending(orderId);
    }
}
