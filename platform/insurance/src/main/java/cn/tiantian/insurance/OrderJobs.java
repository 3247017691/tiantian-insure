package cn.tiantian.insurance;

import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.stereotype.Component;

/** XXL-JOB 兜底补偿任务：关闭超时 QUEUED/PENDING/UNDERWRITING_REVIEW 单据，并重新投递仍为 QUEUED 的投保单。 */
@Component
class OrderJobs {
    private final Orders orders;

    OrderJobs(Orders orders) {
        this.orders = orders;
    }

    @XxlJob("compensateOrders")
    public void compensateOrders() {
        orders.compensate();
    }
}
