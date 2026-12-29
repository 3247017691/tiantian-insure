package cn.tiantian.insurance;

import cn.tiantian.common.domain.OrderView;
import cn.tiantian.common.domain.QuoteRequest;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import cn.tiantian.common.lock.LockProvider;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import static org.junit.jupiter.api.Assertions.*;

/** 模拟分布式锁等待超时（返回 no-op 锁句柄）：落入数据库唯一键与重复查询，不再直接 409。 */
@SpringBootTest(properties = {
    "app.poll=3600000",
    "app.ttl=900",
    "spring.datasource.url=jdbc:h2:mem:lockfallback;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(OrderLockFallbackTest.TimeoutLockConfig.class)
class OrderLockFallbackTest {
    @TestConfiguration
    static class TimeoutLockConfig {
        @Bean
        @Primary
        LockProvider timeoutLockProvider() {
            return (visitor, idempotencyKey) -> () -> {};
        }
    }

    @Autowired Orders orders;

    @Test
    void lockTimeoutFallsBackToDatabaseIdempotencyAndConflictCheck() {
        UUID visitor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        QuoteRequest request = new QuoteRequest("harbor", 28, 300000);

        OrderView first = orders.submit(visitor, key, request);
        OrderView duplicate = orders.submit(visitor, key, request);
        assertEquals(first.id(), duplicate.id());
        assertEquals(1, orders.list(visitor).size());

        ApiException conflict = assertThrows(ApiException.class,
                () -> orders.submit(visitor, key, new QuoteRequest("tide", 28, 10000)));
        assertEquals(ErrorCode.CONFLICT, conflict.errorCode());
        assertEquals(1, orders.list(visitor).size());
    }
}
