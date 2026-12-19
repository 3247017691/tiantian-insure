package cn.tiantian.insurance;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.amqp.support.converter.SimpleMessageConverter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 固定 RabbitMQ 拓扑参数，防止延迟队列 TTL、DLX 路由键或监听目标被误改。 */
class RabbitTopologyTest {
    @Test
    void declaresDurableApplyQueueAndQueueLevelTtlDeadLetterTopology() {
        var config = new RabbitConfig(900);

        Queue apply = config.applyQueue();
        assertEquals("tiantian.apply", apply.getName());
        assertTrue(apply.isDurable());
        assertFalse(apply.isExclusive());
        assertFalse(apply.isAutoDelete());

        DirectExchange applyExchange = config.applyExchange();
        assertEquals("tiantian.apply.exchange", applyExchange.getName());
        assertTrue(applyExchange.isDurable());
        assertFalse(applyExchange.isAutoDelete());
        Binding applyBinding = config.applyBinding();
        assertEquals("tiantian.apply", applyBinding.getDestination());
        assertEquals("tiantian.apply.exchange", applyBinding.getExchange());
        assertEquals("apply", applyBinding.getRoutingKey());

        DirectExchange closeDelayExchange = config.closeDelayExchange();
        assertEquals("tiantian.close.delay.exchange", closeDelayExchange.getName());
        assertTrue(closeDelayExchange.isDurable());

        Queue delay = config.closeDelayQueue();
        assertEquals("tiantian.close.delay", delay.getName());
        assertTrue(delay.isDurable());
        assertEquals(900_000, delay.getArguments().get("x-message-ttl"));
        assertEquals("tiantian.close.exchange", delay.getArguments().get("x-dead-letter-exchange"));
        assertEquals("close", delay.getArguments().get("x-dead-letter-routing-key"));
        Binding delayBinding = config.closeDelayBinding();
        assertEquals("tiantian.close.delay", delayBinding.getDestination());
        assertEquals("tiantian.close.delay.exchange", delayBinding.getExchange());
        assertEquals("close.delay", delayBinding.getRoutingKey());

        DirectExchange closeExchange = config.closeExchange();
        assertEquals("tiantian.close.exchange", closeExchange.getName());
        assertTrue(closeExchange.isDurable());
        Queue close = config.closeQueue();
        assertEquals("tiantian.close", close.getName());
        assertTrue(close.isDurable());
        Binding closeBinding = config.closeBinding();
        assertEquals("tiantian.close", closeBinding.getDestination());
        assertEquals("tiantian.close.exchange", closeBinding.getExchange());
        assertEquals("close", closeBinding.getRoutingKey());
    }

    @Test
    void ttlUsesConfiguredPaymentWindowInMilliseconds() {
        Queue shortDelay = new RabbitConfig(2).closeDelayQueue();
        assertEquals(2_000, shortDelay.getArguments().get("x-message-ttl"));
        assertInstanceOf(Integer.class, shortDelay.getArguments().get("x-message-ttl"));
    }

    @Test
    void keepsStringPayloadConverter() {
        MessageConverter converter = new RabbitConfig(900).messageConverter();
        assertInstanceOf(SimpleMessageConverter.class, converter);
    }

    @Test
    void dispatcherPublishesApplyAndDelayedCloseMessagesWithExplicitRoutingKeys() {
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        var dispatcher = new RabbitOrderDispatcher(rabbit);

        dispatcher.dispatch("order-1");
        verify(rabbit).convertAndSend(
                RabbitConfig.APPLY_EXCHANGE, RabbitConfig.APPLY_KEY, "order-1");

        dispatcher.scheduleClose("order-1");
        verify(rabbit).convertAndSend(
                RabbitConfig.CLOSE_DELAY_EXCHANGE, RabbitConfig.CLOSE_DELAY_KEY, "order-1");
        verifyNoMoreInteractions(rabbit);
    }

    @Test
    void receiversListenOnApplyAndCloseQueuesOnly() throws Exception {
        var applyListener = RabbitReceivers.class.getDeclaredMethod("receive", String.class);
        var closeListener = RabbitReceivers.class.getDeclaredMethod("close", String.class);
        assertArrayEquals(new String[] {RabbitConfig.APPLY_QUEUE},
                applyListener.getAnnotation(RabbitListener.class).queues());
        assertArrayEquals(new String[] {RabbitConfig.CLOSE_QUEUE},
                closeListener.getAnnotation(RabbitListener.class).queues());

        Orders orders = mock(Orders.class);
        var receivers = new RabbitReceivers(orders);
        receivers.receive("order-1");
        verify(orders).accept("order-1");
        receivers.close("order-2");
        verify(orders).closeIfPending("order-2");
        verifyNoMoreInteractions(orders);
        assertFalse(RabbitConfig.CLOSE_DELAY_QUEUE.equals(RabbitConfig.CLOSE_QUEUE));
    }
}
