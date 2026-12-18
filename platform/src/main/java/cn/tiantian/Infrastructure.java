package cn.tiantian;

import java.time.LocalDate;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import com.xxl.job.core.handler.annotation.XxlJob;
import com.xxl.job.core.context.XxlJobHelper;

@Configuration
@Profile("full")
class Infrastructure {
    @Bean Queue queue() { return new Queue("tiantian.apply", true); }
    @Bean XxlJobSpringExecutor executor(@Value("${STACK_PASSWORD}") String token,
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
record Broker(RabbitTemplate rabbit) {
    void send(String id) { rabbit.convertAndSend("tiantian.apply", id); }
}

@Component
@Profile("full")
class Receiver {
    private final Orders orders;
    Receiver(Orders orders) { this.orders = orders; }
    @RabbitListener(queues = "tiantian.apply")
    public void receive(String id) { orders.accept(id); }
}

@Component
class Metrics {
    private final JdbcTemplate db;
    Metrics(JdbcTemplate db) { this.db = db; }

    @XxlJob("aggregateVisits")
    public void aggregate() {
        var day = XxlJobHelper.getJobParam();
        calculate(day == null || day.isBlank() ? LocalDate.now() : LocalDate.parse(day));
    }

    void calculate(LocalDate date) {
        db.update("""
            INSERT INTO daily(day_key,pv,uv,dau)
            SELECT ?, COUNT(*), COUNT(DISTINCT visitor), COUNT(DISTINCT member_id)
            FROM visit WHERE day_key=?
            ON DUPLICATE KEY UPDATE pv=VALUES(pv),uv=VALUES(uv),dau=VALUES(dau)
            """, date.toString(), date.toString());
    }
}

@Component
@Profile("!full")
record LocalMetrics(Metrics metrics) {
    @Scheduled(fixedDelay = 5000)
    public void refresh() { metrics.calculate(LocalDate.now()); }
}
