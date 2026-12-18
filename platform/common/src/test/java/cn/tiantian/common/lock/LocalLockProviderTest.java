package cn.tiantian.common.lock;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocalLockProviderTest {
    private final LockProvider locks = new LocalLockProvider();

    @Test
    void serializesSameVisitorAndIdempotencyKey() throws Exception {
        var acquired = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondEntered = new AtomicBoolean(false);
        Thread holder = new Thread(() -> {
            try (var ignored = locks.acquire("visitor-1", "key-1")) {
                acquired.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        holder.start();
        assertTrue(acquired.await(5, TimeUnit.SECONDS));

        Thread contender = new Thread(() -> {
            try (var ignored = locks.acquire("visitor-1", "key-1")) {
                secondEntered.set(true);
            }
        });
        contender.start();
        Thread.sleep(200);
        assertFalse(secondEntered.get());
        release.countDown();
        contender.join(5000);
        holder.join(5000);
        assertTrue(secondEntered.get());
    }

    @Test
    void allowsDifferentKeysToProceed() throws Exception {
        try (var first = locks.acquire("visitor-1", "key-1");
                var second = locks.acquire("visitor-1", "key-2")) {
            assertNotNull(first);
            assertNotNull(second);
        }
    }
}
