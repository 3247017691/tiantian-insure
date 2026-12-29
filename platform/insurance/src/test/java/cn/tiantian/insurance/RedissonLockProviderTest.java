package cn.tiantian.insurance;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import static org.junit.jupiter.api.Assertions.*;

class RedissonLockProviderTest {
    @Test
    void locksByVisitorAndIdempotencyKeyWithWaitAndLeaseAndUnlocks() {
        var fake = new FakeRedisson();
        var provider = new RedissonLockProvider(fake.client(), 250, 1500);

        try (var ignored = provider.acquire("visitor-1", "key-1")) {
            assertEquals(List.of("tti:lock:order:visitor-1:key-1"), fake.requestedNames);
            assertEquals(250, fake.waitMs);
            assertEquals(1500, fake.leaseMs);
            assertEquals(1, fake.held.get());
        }
        assertEquals(1, fake.unlockAttempts.get());
        assertEquals(0, fake.held.get());
    }

    @Test
    void unlocksOnlyWhenHeldByCurrentThread() {
        var fake = new FakeRedisson();
        fake.heldByCurrentThread = false;
        var provider = new RedissonLockProvider(fake.client(), 100, 1000);

        try (var ignored = provider.acquire("visitor-1", "key-1")) {
            assertNotNull(ignored);
        }
        assertEquals(0, fake.unlockAttempts.get(), "must not call unlock when the lease was lost");
    }

    @Test
    void serializesConcurrentAcquireForSameKeyAndAllowsDifferentKeys() throws Exception {
        var fake = new FakeRedisson();
        var provider = new RedissonLockProvider(fake.client(), 2000, 5000);
        var acquired = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var secondEntered = new AtomicBoolean(false);
        Thread holder = new Thread(() -> {
            try (var ignored = provider.acquire("visitor-1", "key-1")) {
                acquired.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        holder.start();
        assertTrue(acquired.await(5, TimeUnit.SECONDS));

        Thread contender = new Thread(() -> {
            try (var ignored = provider.acquire("visitor-1", "key-1")) {
                secondEntered.set(true);
            }
        });
        contender.start();
        Thread.sleep(200);
        assertFalse(secondEntered.get(), "same visitor+key must wait for the holder");
        release.countDown();
        contender.join(5000);
        holder.join(5000);
        assertTrue(secondEntered.get());

        try (var first = provider.acquire("visitor-1", "key-1");
                var second = provider.acquire("visitor-2", "key-1");
                var third = provider.acquire("visitor-1", "key-2")) {
            assertNotNull(first);
            assertNotNull(second);
            assertNotNull(third);
        }
    }

    @Test
    void returnsNoopHandleWhenLockIsNotAcquired() {
        var fake = new FakeRedisson();
        fake.acquireResult = false;
        var provider = new RedissonLockProvider(fake.client(), 50, 1000);

        try (var handle = provider.acquire("visitor-1", "key-1")) {
            assertNotNull(handle);
        }
        assertEquals(1, fake.requestedNames.size());
        assertEquals(0, fake.unlockAttempts.get());
        assertEquals(0, fake.held.get());
    }

    @Test
    void restoresInterruptFlagAndFailsWhenInterrupted() {
        var fake = new FakeRedisson();
        fake.interrupted.set(true);
        var provider = new RedissonLockProvider(fake.client(), 50, 1000);
        try {
            ApiException exception = assertThrows(ApiException.class,
                    () -> provider.acquire("visitor-1", "key-1"));
            assertEquals(ErrorCode.SERVICE_UNAVAILABLE, exception.errorCode());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    /** 用 Proxy 封装真实 ReentrantLock，避免启动 Redis 也能验证锁语义。 */
    private static final class FakeRedisson {
        final List<String> requestedNames = new CopyOnWriteArrayList<>();
        final Map<String, LockState> locks = new ConcurrentHashMap<>();
        final AtomicInteger unlockAttempts = new AtomicInteger();
        final AtomicInteger held = new AtomicInteger();
        volatile boolean acquireResult = true;
        volatile boolean heldByCurrentThread = true;
        final AtomicBoolean interrupted = new AtomicBoolean();
        volatile long waitMs = -1;
        volatile long leaseMs = -1;

        RedissonClient client() {
            return (RedissonClient) Proxy.newProxyInstance(
                    RedissonClient.class.getClassLoader(),
                    new Class<?>[] {RedissonClient.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getLock" -> {
                            String name = (String) args[0];
                            requestedNames.add(name);
                            yield lockProxy(locks.computeIfAbsent(name, LockState::new));
                        }
                        case "toString" -> "FakeRedissonClient";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }

        private RLock lockProxy(LockState state) {
            return (RLock) Proxy.newProxyInstance(
                    RLock.class.getClassLoader(),
                    new Class<?>[] {RLock.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "tryLock" -> {
                            if (args.length != 3 || !(args[0] instanceof Long)) {
                                throw new UnsupportedOperationException("unexpected tryLock overload");
                            }
                            waitMs = (Long) args[0];
                            leaseMs = (Long) args[1];
                            if (interrupted.get()) throw new InterruptedException("fake interrupt");
                            boolean acquired = acquireResult
                                    && state.mutex.tryLock(waitMs, (TimeUnit) args[2]);
                            if (acquired) held.incrementAndGet();
                            yield acquired;
                        }
                        case "unlock" -> {
                            unlockAttempts.incrementAndGet();
                            if (!state.mutex.isHeldByCurrentThread()) {
                                throw new IllegalMonitorStateException("not held by current thread");
                            }
                            held.decrementAndGet();
                            state.mutex.unlock();
                            yield null;
                        }
                        case "isHeldByCurrentThread" -> heldByCurrentThread
                                && state.mutex.isHeldByCurrentThread();
                        case "getName" -> state.name;
                        case "toString" -> "FakeRLock(" + state.name + ")";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    private static final class LockState {
        private final String name;
        private final ReentrantLock mutex = new ReentrantLock();

        private LockState(String name) {
            this.name = name;
        }
    }
}
