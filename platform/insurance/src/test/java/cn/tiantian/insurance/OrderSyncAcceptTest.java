package cn.tiantian.insurance;

import cn.tiantian.common.dispatch.OrderDispatcher;
import cn.tiantian.common.domain.OrderState;
import cn.tiantian.common.domain.OrderView;
import cn.tiantian.common.domain.QuoteRequest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import static org.junit.jupiter.api.Assertions.*;

/** opt-in 同步受理基线：QUEUED 建单后立即 accept 并返回 PENDING，不投递异步受理队列。 */
@SpringBootTest(properties = {
    "app.poll=3600000",
    "app.ttl=900",
    "app.sync-accept=true",
    "spring.datasource.url=jdbc:h2:mem:syncaccept;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(OrderSyncAcceptTest.RecordingConfig.class)
class OrderSyncAcceptTest {
    @TestConfiguration
    static class RecordingConfig {
        @Bean
        @Primary
        RecordingDispatcher recordingDispatcher() {
            return new RecordingDispatcher();
        }
    }

    static final class RecordingDispatcher implements OrderDispatcher {
        final List<String> dispatched = new CopyOnWriteArrayList<>();
        final List<String> scheduledClose = new CopyOnWriteArrayList<>();

        @Override
        public void dispatch(String orderId) {
            dispatched.add(orderId);
        }

        @Override
        public void scheduleClose(String orderId) {
            scheduledClose.add(orderId);
        }
    }

    @Autowired Orders orders;
    @Autowired RecordingDispatcher dispatcher;

    @Test
    void syncAcceptReturnsPendingWithoutDispatchingApplyMessage() {
        UUID visitor = UUID.randomUUID();
        OrderView created = orders.submit(visitor, UUID.randomUUID(),
                new QuoteRequest("harbor", 28, 300000));

        assertEquals(OrderState.PENDING, created.state());
        assertEquals(OrderState.PENDING, orders.get(created.id(), visitor).state());
        assertTrue(dispatcher.dispatched.isEmpty(),
                "sync accept must not dispatch the async apply message");
        assertEquals(List.of(created.id()), dispatcher.scheduledClose,
                "sync accept must still schedule the delayed close");
    }
}
