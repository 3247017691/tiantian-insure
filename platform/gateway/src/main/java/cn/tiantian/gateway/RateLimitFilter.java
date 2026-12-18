package cn.tiantian.gateway;

import cn.tiantian.common.api.RequestHeaders;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** 轻量内存限流：按访客（缺失时按来源地址）限制 /api 请求速率。 */
@Component
class RateLimitFilter implements GlobalFilter, Ordered {
    private static final int CLEANUP_THRESHOLD = 4096;

    private final int requests;
    private final long windowMillis;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    RateLimitFilter(
            @Value("${app.rate-limit.requests:120}") int requests,
            @Value("${app.rate-limit.window-seconds:10}") long windowSeconds) {
        this.requests = requests;
        this.windowMillis = Math.max(1, windowSeconds) * 1000;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        var path = exchange.getRequest().getURI().getPath();
        if (requests <= 0 || !(path.equals("/api") || path.startsWith("/api/"))) {
            return chain.filter(exchange);
        }
        if (allow(key(exchange))) {
            return chain.filter(exchange);
        }
        var response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body = "{\"code\":\"TOO_MANY_REQUESTS\",\"message\":\"请求过于频繁\"}"
                .getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = response.bufferFactory().wrap(body);
        return response.writeWith(Mono.just(buffer));
    }

    private String key(ServerWebExchange exchange) {
        String visitor = exchange.getRequest().getHeaders().getFirst(RequestHeaders.X_VISITOR);
        if (visitor != null && !visitor.isBlank()) return "visitor:" + visitor;
        var remote = exchange.getRequest().getRemoteAddress();
        return "address:" + (remote == null ? "unknown" : remote.getAddress().getHostAddress());
    }

    private boolean allow(String key) {
        long now = System.currentTimeMillis();
        if (windows.size() > CLEANUP_THRESHOLD) {
            windows.entrySet().removeIf(entry -> {
                synchronized (entry.getValue()) {
                    return now - entry.getValue().start >= windowMillis;
                }
            });
        }
        var window = windows.computeIfAbsent(key, ignored -> new Window(now));
        synchronized (window) {
            if (now - window.start >= windowMillis) {
                window.start = now;
                window.count = 0;
            }
            if (window.count >= requests) return false;
            window.count++;
            return true;
        }
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    private static final class Window {
        private long start;
        private int count;

        private Window(long start) {
            this.start = start;
        }
    }
}
