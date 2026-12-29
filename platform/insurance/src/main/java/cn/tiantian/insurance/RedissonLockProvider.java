package cn.tiantian.insurance;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import cn.tiantian.common.lock.LockProvider;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

/** 全栈模式下按访客与幂等请求号获取 Redisson 分布式锁。 */
final class RedissonLockProvider implements LockProvider {
    static final String KEY_PREFIX = "tti:lock:order:";

    private final RedissonClient redisson;
    private final long waitMs;
    private final long leaseMs;

    RedissonLockProvider(RedissonClient redisson, long waitMs, long leaseMs) {
        this.redisson = Objects.requireNonNull(redisson, "redisson");
        if (waitMs < 0) throw new IllegalArgumentException("waitMs must not be negative");
        if (leaseMs <= 0) throw new IllegalArgumentException("leaseMs must be positive");
        this.waitMs = waitMs;
        this.leaseMs = leaseMs;
    }

    @Override
    public LockHandle acquire(String visitor, String idempotencyKey) {
        Objects.requireNonNull(visitor, "visitor");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        RLock lock = redisson.getLock(KEY_PREFIX + visitor + ":" + idempotencyKey);
        boolean acquired;
        try {
            acquired = lock.tryLock(waitMs, leaseMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "获取分布式锁被中断");
        }
        if (!acquired) {
            // 锁等待超时不应直接返回 409：放弃本次互斥保护，交由数据库联合唯一键与重复查询兜底。
            return NoopLockHandle.INSTANCE;
        }
        return new RedissonLockHandle(lock);
    }

    private enum NoopLockHandle implements LockHandle {
        INSTANCE;

        @Override
        public void close() {}
    }

    private static final class RedissonLockHandle implements LockHandle {
        private final RLock lock;
        private final AtomicBoolean released = new AtomicBoolean();

        private RedissonLockHandle(RLock lock) {
            this.lock = lock;
        }

        @Override
        public void close() {
            if (!released.compareAndSet(false, true)) return;
            try {
                // 锁可能因租约到期或 Redis 抖动已经不再由当前线程持有，绝不盲目解锁。
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            } catch (RuntimeException ignored) {
                // 解锁失败时租约会自动过期；不覆盖业务请求已经产生的结果。
            }
        }
    }
}
