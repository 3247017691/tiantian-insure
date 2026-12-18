package cn.tiantian.insurance;

import cn.tiantian.common.dispatch.OrderDispatcher;
import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Configuration
@Profile("full")
class Infrastructure {
    @Bean
    Queue queue() {
        return new Queue("tiantian.apply", true);
    }

    @Bean
    OrderDispatcher orderDispatcher(RabbitTemplate rabbit) {
        return id -> rabbit.convertAndSend("tiantian.apply", id);
    }

    @Bean
    XxlJobSpringExecutor executor(
            @Value("${STACK_PASSWORD}") String token,
            @Value("${REGISTER_IP:127.0.0.1}") String ip) {
        var executor = new XxlJobSpringExecutor();
        executor.setAppname("tiantian");
        executor.setAdminAddresses("http://127.0.0.1:18080/xxl-job-admin");
        executor.setAccessToken(token);
        executor.setIp(ip);
        executor.setPort(19999);
        executor.setLogPath(".runtime/xxl");
        return executor;
    }
}

@Component
@Profile("full")
class Receiver {
    private final Orders orders;

    Receiver(Orders orders) {
        this.orders = orders;
    }

    @RabbitListener(queues = "tiantian.apply")
    public void receive(String id) {
        orders.accept(id);
    }
}
