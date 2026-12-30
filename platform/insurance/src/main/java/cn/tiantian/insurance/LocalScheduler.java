package cn.tiantian.insurance;

import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 本地无 Docker 模式的内存定时器：受理 QUEUED 并关闭超时单。 */
@Component
@Profile("!full")
class LocalScheduler {
    private final Orders orders;

    LocalScheduler(Orders orders) {
        this.orders = orders;
    }

    @Scheduled(fixedDelayString = "${app.poll:1500}")
    void poll() {
        orders.compensate();
    }
}
