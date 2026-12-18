package cn.tiantian.common.dispatch;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocalOrderDispatcherTest {
    @Test
    void dispatchesQueuedOrderIdAsynchronously() throws Exception {
        var received = new AtomicReference<String>();
        var latch = new CountDownLatch(1);
        try (var dispatcher = new LocalOrderDispatcher(id -> {
            received.set(id);
            latch.countDown();
        })) {
            dispatcher.dispatch("order-1");
            assertTrue(latch.await(5, TimeUnit.SECONDS));
            assertEquals("order-1", received.get());
        }
    }
}
