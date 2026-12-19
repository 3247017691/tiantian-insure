package cn.tiantian.insurance;

import java.time.LocalDate;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("!full")
record LocalMetrics(Metrics metrics) {
    @Scheduled(fixedDelayString = "${app.metrics.poll:5000}")
    public void refresh() {
        metrics.calculate(LocalDate.now());
    }
}
