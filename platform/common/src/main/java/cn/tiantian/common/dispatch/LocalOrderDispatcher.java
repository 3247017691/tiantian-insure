package cn.tiantian.common.dispatch;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 本地模式使用的内存定时调度器，替代 RabbitMQ 异步受理通道。 */
public final class LocalOrderDispatcher implements OrderDispatcher, AutoCloseable {
    private final Consumer<String> acceptor;
    private final ScheduledExecutorService scheduler;

    public LocalOrderDispatcher(Consumer<String> acceptor) {
        this.acceptor = Objects.requireNonNull(acceptor, "acceptor");
        this.scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            var thread = new Thread(task, "local-order-dispatcher");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void dispatch(String orderId) {
        Objects.requireNonNull(orderId, "orderId");
        scheduler.schedule(() -> {
            try {
                acceptor.accept(orderId);
            } catch (RuntimeException ignored) {
                // 受理失败由下一次兜底扫描重试，调度线程保持存活。
            }
        }, 0, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}
