package cn.tiantian.insurance;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.amqp.support.converter.SimpleMessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 全栈模式 RabbitMQ 拓扑：投保队列异步受理；进入 PENDING 后投递到队列级 TTL 延迟队列，
 * 到期经死信交换机显式路由到关单队列。延迟队列不绑定任何消费者。
 */
@Configuration
@Profile("full")
class RabbitConfig {
    static final String APPLY_EXCHANGE = "tiantian.apply.exchange";
    static final String APPLY_QUEUE = "tiantian.apply";
    static final String APPLY_KEY = "apply";

    static final String CLOSE_DELAY_EXCHANGE = "tiantian.close.delay.exchange";
    static final String CLOSE_DELAY_QUEUE = "tiantian.close.delay";
    static final String CLOSE_DELAY_KEY = "close.delay";

    static final String CLOSE_EXCHANGE = "tiantian.close.exchange";
    static final String CLOSE_QUEUE = "tiantian.close";
    static final String CLOSE_KEY = "close";

    private final int ttlMillis;

    RabbitConfig(@Value("${app.ttl:900}") long ttlSeconds) {
        if (ttlSeconds <= 0 || ttlSeconds * 1000L > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("app.ttl must be positive and fit in queue TTL milliseconds");
        }
        this.ttlMillis = Math.toIntExact(ttlSeconds * 1000L);
    }

    @Bean
    DirectExchange applyExchange() {
        return new DirectExchange(APPLY_EXCHANGE, true, false);
    }

    @Bean
    Queue applyQueue() {
        return QueueBuilder.durable(APPLY_QUEUE).build();
    }

    @Bean
    Binding applyBinding() {
        return BindingBuilder.bind(applyQueue()).to(applyExchange()).with(APPLY_KEY);
    }

    @Bean
    DirectExchange closeDelayExchange() {
        return new DirectExchange(CLOSE_DELAY_EXCHANGE, true, false);
    }

    @Bean
    Queue closeDelayQueue() {
        return QueueBuilder.durable(CLOSE_DELAY_QUEUE)
                .ttl(ttlMillis)
                .deadLetterExchange(CLOSE_EXCHANGE)
                .deadLetterRoutingKey(CLOSE_KEY)
                .build();
    }

    @Bean
    Binding closeDelayBinding() {
        return BindingBuilder.bind(closeDelayQueue()).to(closeDelayExchange()).with(CLOSE_DELAY_KEY);
    }

    @Bean
    DirectExchange closeExchange() {
        return new DirectExchange(CLOSE_EXCHANGE, true, false);
    }

    @Bean
    Queue closeQueue() {
        return QueueBuilder.durable(CLOSE_QUEUE).build();
    }

    @Bean
    Binding closeBinding() {
        return BindingBuilder.bind(closeQueue()).to(closeExchange()).with(CLOSE_KEY);
    }

    /** 明确保持字符串明文负载，避免其它 JSON 转换器把投保单号加上引号与类型头。 */
    @Bean
    MessageConverter messageConverter() {
        return new SimpleMessageConverter();
    }
}
