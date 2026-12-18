package cn.tiantian.gateway;

import cn.tiantian.common.api.RequestHeaders;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import reactor.core.publisher.Mono;

/** 本地模式路由到静态端口，全栈模式通过 app.routing.* 切换为 Nacos lb:// 服务名。 */
@Configuration
class GatewayRoutes {
    @Bean
    RouteLocator tiantianRoutes(
            RouteLocatorBuilder builder,
            @Value("${app.routing.insurance}") String insurance,
            @Value("${app.routing.rule}") String rule,
            @Value("${app.routing.advisor}") String advisor) {
        return builder.routes()
                .route("advisor", route -> route
                        .path("/api/chat")
                        .filters(filters -> filters
                                .rewritePath("/api/chat", "/chat")
                                // 旧版由保险服务把 X-Visitor 写入助手请求体，这里保持同一契约。
                                .modifyRequestBody(
                                        Map.class,
                                        Map.class,
                                        MediaType.APPLICATION_JSON_VALUE,
                                        (exchange, body) -> {
                                            Map<String, Object> payload = new LinkedHashMap<>();
                                            if (body != null) {
                                                ((Map<?, ?>) body).forEach(
                                                        (key, value) -> payload.put(String.valueOf(key), value));
                                            }
                                            String visitor = exchange.getRequest()
                                                    .getHeaders()
                                                    .getFirst(RequestHeaders.X_VISITOR);
                                            if (visitor != null) payload.put("visitor", visitor);
                                            return Mono.just(payload);
                                        }))
                        .uri(advisor))
                .route("insurance", route -> route
                        .path("/api/**")
                        .uri(insurance))
                .route("rule", route -> route
                        .path("/sse", "/mcp/**")
                        .uri(rule))
                .build();
    }
}
