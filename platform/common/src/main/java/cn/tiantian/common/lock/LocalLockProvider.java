package cn.tiantian.common.lock;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/** 本地模式使用的 JVM 分段锁，避免依赖任何外部中间件。 */
public final class LocalLockProvider implements LockProvider {
    private static final int DEFAULT_STRIPES = 64;

    private final ReentrantLock[] stripes;

    public LocalLockProvider() {
        this(DEFAULT_STRIPES);
    }

    public LocalLockProvider(int stripes) {
        if (stripes <= 0) throw new IllegalArgumentException("stripes must be positive");
        this.stripes = new ReentrantLock[stripes];
        for (int i = 0; i < stripes; i++) this.stripes[i] = new ReentrantLock();
    }

    @Override
    public LockHandle acquire(String visitor, String idempotencyKey) {
        Objects.requireNonNull(visitor, "visitor");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        var token = visitor + ":" + idempotencyKey;
        var lock = stripes[Math.floorMod(token.hashCode(), stripes.length)];
        lock.lock();
        return new LocalLockHandle(lock);
    }

    private static final class LocalLockHandle implements LockHandle {
        private final ReentrantLock lock;
        private final AtomicBoolean released = new AtomicBoolean();

        private LocalLockHandle(ReentrantLock lock) {
            this.lock = lock;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) lock.unlock();
        }
    }
}
