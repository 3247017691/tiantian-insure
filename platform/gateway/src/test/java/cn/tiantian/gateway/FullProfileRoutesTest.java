package cn.tiantian.gateway;

import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

/** 全栈 profile 下 Java 服务路由切换为 Nacos lb:// 服务名，助手保持静态地址。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.cloud.nacos.discovery.enabled=false",
            "spring.cloud.nacos.discovery.register-enabled=false",
            "spring.cloud.discovery.enabled=false"
        })
@ActiveProfiles("full")
class FullProfileRoutesTest {
    @Autowired RouteLocator routes;
    @Value("${spring.application.name}") String applicationName;

    @Test
    void fullProfileRoutesUseLoadBalancedServiceNames() {
        assertEquals("tiantian-gateway", applicationName);
        Map<String, String> uris = routes.getRoutes().collectList().block().stream()
                .collect(Collectors.toMap(Route::getId, route -> route.getUri().toString()));
        assertEquals("lb://tiantian-insurance", uris.get("insurance"));
        assertEquals("lb://tiantian-rule", uris.get("rule"));
        assertEquals("http://127.0.0.1:8181", uris.get("advisor"));
    }
}
