package cn.tiantian.insurance;

import cn.tiantian.common.domain.OrderState;
import cn.tiantian.common.domain.QuoteRequest;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"app.poll=3600000", "app.ttl=900"})
class FlowTest {
    @Autowired Pricing pricing;
    @Autowired Orders orders;
    @Autowired JdbcTemplate db;
    final QuoteRequest health = new QuoteRequest("harbor", 31, 300000);

    @Test
    void quote() {
        var first = pricing.quote(health);
        assertEquals(new BigDecimal("540.00"), first.premium());
        assertEquals("harbor-basic", first.planId());
        assertEquals("PROTECTION", first.strategy());
        assertEquals(6, first.factors().size());
        assertEquals(0, new BigDecimal("1.8").compareTo(first.totalFactor()));
        assertEquals(2, first.coverages().size());

        var age30 = pricing.quote(new QuoteRequest("harbor", 30, 300000));
        assertEquals(new BigDecimal("360.00"), age30.premium());
        assertEquals(0, new BigDecimal("1.2").compareTo(age30.totalFactor()));

        var multi = pricing.quote(new QuoteRequest("harbor", "harbor-basic", 28,
                "FEMALE", 2, false, 1, 1, 300000));
        assertEquals(new BigDecimal("470.25"), multi.premium());
        assertEquals("26-30", multi.factors().get(0).value());
        assertEquals(new BigDecimal("240000.00"), multi.coverages().get(0).benefitAmount());

        var tide = pricing.quote(new QuoteRequest("tide", 26, 10000));
        assertEquals("SAVINGS", tide.strategy());
        assertEquals(new BigDecimal("52765.68"), tide.maturity());
        assertEquals(5, tide.benefitSchedule().size());
        assertEquals(new BigDecimal("52765.68"),
                tide.benefitSchedule().get(4).maturityBenefit());
        assertEquals(new BigDecimal("20543.24"),
                tide.benefitSchedule().get(1).accumulatedValue());

        assertThrows(ResponseStatusException.class, () -> pricing.quote(new QuoteRequest("harbor", 17, 10000)));
    }

    @Test
    void idempotentOrder() {
        var visitor = UUID.randomUUID();
        var key = UUID.randomUUID();
        var ids = IntStream.range(0, 8).parallel()
                .mapToObj(i -> orders.submit(visitor, key, health).id())
                .distinct()
                .toList();
        assertEquals(1, ids.size());
        String id = ids.get(0);
        assertThrows(ResponseStatusException.class, () -> orders.get(id, UUID.randomUUID()));
        assertThrows(ResponseStatusException.class, () -> orders.submit(visitor, key, new QuoteRequest("tide", 30, 10000)));
        orders.accept(id);
        assertFalse(orders.confirm(id, BigDecimal.ONE));
        assertTrue(orders.confirm(id, new BigDecimal("540")));
        String policy = orders.get(id, visitor).policy();
        assertNotNull(policy);
        assertTrue(orders.confirm(id, new BigDecimal("540")));
        orders.accept(id);
        assertEquals(policy, orders.get(id, visitor).policy());
    }

    @Test
    void expired() {
        var visitor = UUID.randomUUID();
        var order = orders.submit(visitor, UUID.randomUUID(), health);
        orders.accept(order.id());
        db.update("UPDATE application_order SET expires=0 WHERE id=?", order.id());
        assertFalse(orders.confirm(order.id(), order.premium()));
        orders.compensate();
        assertEquals(OrderState.CLOSED, orders.get(order.id(), visitor).state());
    }
}
