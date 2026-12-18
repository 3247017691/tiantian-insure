package cn.tiantian.insurance;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import java.time.LocalDate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class Metrics {
    private final JdbcTemplate db;

    Metrics(JdbcTemplate db) {
        this.db = db;
    }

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
