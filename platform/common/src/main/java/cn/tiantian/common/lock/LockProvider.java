package cn.tiantian.common.lock;

/** 按访客与幂等请求号加锁的薄基础设施抽象。 */
public interface LockProvider {
    LockHandle acquire(String visitor, String idempotencyKey);

    interface LockHandle extends AutoCloseable {
        @Override
        void close();
    }
}
