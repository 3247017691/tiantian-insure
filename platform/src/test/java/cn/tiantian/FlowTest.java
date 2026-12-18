package cn.tiantian;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"app.poll=3600000"})
class FlowTest {
    @Autowired Pricing pricing;
    @Autowired Orders orders;
    @Autowired Screening screening;
    @Autowired JdbcTemplate db;
    final Pricing.Input health = new Pricing.Input("harbor",31,300000);

    @Test void quote() {
        assertEquals(new BigDecimal("540.00"),pricing.quote(health).premium());
        assertEquals(new BigDecimal("360.00"),pricing.quote(new Pricing.Input("harbor",30,300000)).premium());
        assertTrue(pricing.quote(new Pricing.Input("tide",26,10000)).maturity().intValue()>50000);
        assertThrows(ResponseStatusException.class, () -> pricing.quote(new Pricing.Input("harbor",17,10000)));
    }

    @Test void ruleBoundaries() {
        assertEquals("演示初筛通过", screening.screen(55,false));
        assertEquals("转人工复核", screening.screen(56,false));
        assertEquals("转人工复核", screening.screen(32,true));
    }

    @Test void idempotentOrder() {
        var visitor = UUID.randomUUID();
        var key = UUID.randomUUID();
        var ids = IntStream.range(0,8).parallel().mapToObj(i -> orders.submit(visitor,key,health).id()).distinct().toList();
        assertEquals(1,ids.size());
        String id = ids.get(0);
        assertThrows(ResponseStatusException.class, () -> orders.get(id,UUID.randomUUID()));
        assertThrows(ResponseStatusException.class, () -> orders.submit(visitor,key,new Pricing.Input("tide",30,10000)));
        orders.accept(id);
        assertFalse(orders.confirm(id,BigDecimal.ONE));
        assertTrue(orders.confirm(id,new BigDecimal("540")));
        String policy = orders.get(id,visitor).policy();
        assertNotNull(policy);
        assertTrue(orders.confirm(id,new BigDecimal("540")));
        orders.accept(id);
        assertEquals(policy, orders.get(id,visitor).policy());
    }

    @Test void expired() {
        var visitor = UUID.randomUUID();
        var order = orders.submit(visitor,UUID.randomUUID(),health);
        orders.accept(order.id());
        db.update("UPDATE application_order SET expires=0 WHERE id=?",order.id());
        assertFalse(orders.confirm(order.id(),order.premium()));
        orders.dispatch();
        assertEquals("CLOSED",orders.get(order.id(),visitor).state());
    }
}
