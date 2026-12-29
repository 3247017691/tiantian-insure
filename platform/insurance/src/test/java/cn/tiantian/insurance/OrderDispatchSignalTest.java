package cn.tiantian.insurance;

import cn.tiantian.common.dispatch.OrderDispatcher;
import cn.tiantian.common.domain.OrderState;
import cn.tiantian.common.domain.OrderView;
import cn.tiantian.common.domain.QuoteRequest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

/** 验证仅当投保单真正进入 PENDING 时才安排延迟关单，不依赖真实 RabbitMQ。 */
@SpringBootTest(properties = {
    "app.poll=3600000",
    "app.ttl=900",
    "spring.datasource.url=jdbc:h2:mem:dispatch;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@Import(OrderDispatchSignalTest.RecordingConfig.class)
class OrderDispatchSignalTest {
    private static final RuleStub RULES = RuleStub.start();

    @DynamicPropertySource
    static void ruleService(DynamicPropertyRegistry properties) {
        properties.add("app.rule.base-url", RULES::baseUrl);
    }

    @AfterAll
    static void stopRules() {
        RULES.close();
    }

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

    @BeforeEach
    void reset() {
        dispatcher.dispatched.clear();
        dispatcher.scheduledClose.clear();
    }

    @Test
    void schedulesDelayedCloseOnlyOnceWhenQueuedOrderIsAccepted() {
        UUID visitor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        OrderView created = orders.submit(visitor, key, new QuoteRequest("harbor", 30, 300000));
        assertEquals(OrderState.QUEUED, created.state());
        assertEquals(List.of(created.id()), dispatcher.dispatched,
                "submission must immediately publish the apply message");
        assertTrue(dispatcher.scheduledClose.isEmpty(), "submission must not schedule close");

        dispatcher.dispatched.clear();
        orders.compensate();
        assertTrue(dispatcher.dispatched.contains(created.id()), "compensation re-dispatches QUEUED order");
        assertTrue(dispatcher.scheduledClose.isEmpty(), "re-dispatch must not schedule close");

        orders.accept(created.id());
        assertEquals(OrderState.PENDING, orders.get(created.id(), visitor).state());
        assertEquals(List.of(created.id()), dispatcher.scheduledClose);

        orders.accept(created.id());
        assertEquals(List.of(created.id()), dispatcher.scheduledClose,
                "duplicate accept must not send a second delayed close");
    }

    @Test
    void manualReviewSchedulesDelayedCloseOnlyAfterApproval() {
        UUID visitor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        String underwriting = RULES.manualReview(visitor.toString(), "harbor", 30, 1);
        OrderView created = orders.submit(visitor, key,
                new QuoteRequest("harbor", 30, 300000).withUnderwritingId(underwriting));
        assertEquals(OrderState.UNDERWRITING_REVIEW, created.state());
        assertTrue(dispatcher.dispatched.isEmpty(), "manual review must not enter the apply queue");
        assertTrue(dispatcher.scheduledClose.isEmpty(), "manual review must not schedule close");

        orders.compensate();
        assertEquals(OrderState.UNDERWRITING_REVIEW, orders.get(created.id(), visitor).state());
        assertTrue(dispatcher.scheduledClose.isEmpty());

        long before = System.currentTimeMillis();
        OrderView approved = orders.approve(created.id());
        assertEquals(OrderState.PENDING, approved.state());
        assertTrue(approved.expires() >= before + 899_000,
                "approval must reset expiry to now + ttl, expires=" + approved.expires());
        assertEquals(List.of(created.id()), dispatcher.scheduledClose);

        assertThrows(ResponseStatusException.class, () -> orders.approve(created.id()));
        assertEquals(List.of(created.id()), dispatcher.scheduledClose,
                "rejected re-approval must not schedule another close");
    }

    @Test
    void rejectedManualReviewDoesNotScheduleDelayedClose() {
        UUID visitor = UUID.randomUUID();
        String underwriting = RULES.manualReview(visitor.toString(), "harbor", 30, 1);
        OrderView created = orders.submit(visitor, UUID.randomUUID(),
                new QuoteRequest("harbor", 30, 300000).withUnderwritingId(underwriting));
        assertEquals(OrderState.UNDERWRITING_REVIEW, created.state());

        assertEquals(OrderState.CLOSED, orders.reject(created.id()).state());
        assertTrue(dispatcher.scheduledClose.isEmpty());
    }
}
