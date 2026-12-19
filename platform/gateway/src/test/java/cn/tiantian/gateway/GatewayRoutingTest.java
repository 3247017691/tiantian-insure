package cn.tiantian.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.junit.jupiter.api.Assertions.*;

/** 网关作为唯一外部入口的 HTTP 行为测试，下游用本机桩服务代替。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.cloud.nacos.discovery.enabled=false",
            "app.rate-limit.requests=5",
            "app.rate-limit.window-seconds=60"
        })
class GatewayRoutingTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Stub INSURANCE = Stub.start();
    private static final Stub RULE = Stub.start();
    private static final Stub ADVISOR = Stub.start();

    @LocalServerPort int port;
    private WebTestClient http;

    @DynamicPropertySource
    static void routes(DynamicPropertyRegistry props) {
        props.add("app.routing.insurance", INSURANCE::baseUrl);
        props.add("app.routing.rule", RULE::baseUrl);
        props.add("app.routing.advisor", ADVISOR::baseUrl);
    }

    @AfterAll
    static void stopStubs() {
        INSURANCE.close();
        RULE.close();
        ADVISOR.close();
    }

    @BeforeEach
    void client() {
        http = WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Test
    void routesApiRequestsToInsuranceAndForwardsIdentityHeaders() {
        String visitor = UUID.randomUUID().toString();
        String key = UUID.randomUUID().toString();
        JsonNode echo = http.get().uri("/api/products")
                .header("X-Visitor", visitor)
                .header("X-Admin", "admin-secret")
                .header("Idempotency-Key", key)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(echo);
        assertEquals("GET", echo.get("method").asText());
        assertEquals("/api/products", echo.get("path").asText());
        assertEquals(visitor, header(echo, "X-Visitor"));
        assertEquals("admin-secret", header(echo, "X-Admin"));
        assertEquals(key, header(echo, "Idempotency-Key"));

        String payload = "{\"product\":\"harbor\",\"age\":28,\"amount\":300000}";
        JsonNode submitted = http.post().uri("/api/orders")
                .header("Content-Type", "application/json")
                .header("X-Visitor", visitor)
                .header("Idempotency-Key", key)
                .bodyValue(payload)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(submitted);
        assertEquals("/api/orders", submitted.get("path").asText());
        assertEquals(payload, submitted.get("body").asText());
        assertEquals(visitor, header(submitted, "X-Visitor"));
    }

    @Test
    void preservesDownstreamErrorStatus() {
        http.get().uri("/api/orders/conflict")
                .header("X-Visitor", UUID.randomUUID().toString())
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody(JsonNode.class)
                .value(body -> assertEquals("/api/orders/conflict", body.get("path").asText()));
    }

    @Test
    void forwardsAlipayFormNotificationToInsurance() {
        String body = "out_trade_no=abc&trade_status=TRADE_SUCCESS";
        JsonNode echo = http.post().uri("/api/alipay/notify")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(echo);
        assertEquals("/api/alipay/notify", echo.get("path").asText());
        assertEquals(body, echo.get("body").asText());
        assertTrue(header(echo, "Content-Type").startsWith("application/x-www-form-urlencoded"));
    }

    @Test
    void rewritesChatPathToAdvisorAndAddsVisitor() throws Exception {
        String visitor = UUID.randomUUID().toString();
        String payload = "{\"text\":\"我的保单\"}";
        JsonNode echo = http.post().uri("/api/chat")
                .header("Content-Type", "application/json")
                .header("X-Visitor", visitor)
                .bodyValue(payload)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(echo);
        assertEquals("/chat", echo.get("path").asText());
        assertEquals("POST", echo.get("method").asText());
        JsonNode forwarded = JSON.readTree(echo.get("body").asText());
        assertEquals("我的保单", forwarded.get("text").asText());
        assertEquals(visitor, forwarded.get("visitor").asText());
    }

    @Test
    void rejectsChatWithoutValidVisitorHeader() {
        http.post().uri("/api/chat")
                .header("Content-Type", "application/json")
                .bodyValue("{\"text\":\"我的保单\"}")
                .exchange()
                .expectStatus().isBadRequest();
        http.post().uri("/api/chat")
                .header("Content-Type", "application/json")
                .header("X-Visitor", "not-a-uuid")
                .bodyValue("{\"text\":\"我的保单\"}")
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void routesSseAndMcpMessageEndpointToRule() {
        String sse = http.get().uri("/sse")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        assertNotNull(sse);
        assertTrue(sse.contains("event: endpoint"), sse);
        assertTrue(sse.contains("/mcp/message?sessionId=test"), sse);

        String payload = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        JsonNode echo = http.post().uri("/mcp/message?sessionId=test")
                .header("Content-Type", "application/json")
                .bodyValue(payload)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertNotNull(echo);
        assertEquals("/mcp/message", echo.get("path").asText());
        assertEquals("sessionId=test", echo.get("query").asText());
        assertEquals(payload, echo.get("body").asText());
    }

    @Test
    void servesStaticWorkbenchFiles() {
        String index = http.get().uri("/")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        assertNotNull(index);
        assertTrue(index.contains("<html"), index);
        String script = http.get().uri("/app.js")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        assertNotNull(script);
        assertTrue(script.contains("./js/main.js"), script);
        for (String asset : List.of(
                "/style.css",
                "/bay.svg",
                "/js/main.js",
                "/js/ui.js",
                "/js/engine/offline.js",
                "/js/engine/catalog-data.js",
                "/js/engine/pricing.js",
                "/js/views/quote.js",
                "/js/views/advisor.js",
                "/js/views/orders.js",
                "/js/views/admin.js",
                "/js/views/report.js",
                "/data/evaluation.json",
                "/data/knowledge.json",
                "/data/benchmarks.json")) {
            http.get().uri(asset).exchange().expectStatus().isOk();
        }
    }

    @Test
    void rateLimitsApiRequestsPerVisitor() {
        String visitor = UUID.randomUUID().toString();
        for (int i = 0; i < 5; i++) {
            http.get().uri("/api/products")
                    .header("X-Visitor", visitor)
                    .exchange()
                    .expectStatus().isOk();
        }
        http.get().uri("/api/products")
                .header("X-Visitor", visitor)
                .exchange()
                .expectStatus().isEqualTo(429);
        // 其他访客与静态资源不受该访客的限流窗口影响。
        http.get().uri("/api/products")
                .header("X-Visitor", UUID.randomUUID().toString())
                .exchange()
                .expectStatus().isOk();
        http.get().uri("/").exchange().expectStatus().isOk();
    }

    private static String header(JsonNode echo, String name) {
        JsonNode headers = echo.get("headers");
        if (headers == null) return null;
        var fields = headers.fields();
        while (fields.hasNext()) {
            var entry = fields.next();
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue().asText();
            }
        }
        return null;
    }

    private record Recorded(String method, String path, String query, Map<String, String> headers, String body) {}

    private static final class Stub implements AutoCloseable {
        private final HttpServer server;
        private final List<Recorded> received = new CopyOnWriteArrayList<>();

        private Stub(HttpServer server) {
            this.server = server;
        }

        static Stub start() {
            try {
                var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                var stub = new Stub(server);
                server.createContext("/", stub::handle);
                server.start();
                return stub;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        private void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
            var uri = exchange.getRequestURI();
            var headers = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
            exchange.getRequestHeaders().forEach((k, v) -> headers.put(k, String.join(",", v)));
            byte[] body = exchange.getRequestBody().readAllBytes();
            received.add(new Recorded(exchange.getRequestMethod(), uri.getPath(), uri.getRawQuery(),
                    headers, new String(body, StandardCharsets.UTF_8)));
            if (uri.getPath().equals("/sse")) {
                byte[] out = "event: endpoint\ndata: /mcp/message?sessionId=test\n\n"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
                return;
            }
            var echo = new LinkedHashMap<String, Object>();
            echo.put("method", exchange.getRequestMethod());
            echo.put("path", uri.getPath());
            echo.put("query", uri.getRawQuery());
            echo.put("headers", headers);
            echo.put("body", new String(body, StandardCharsets.UTF_8));
            byte[] out = JSON.writeValueAsBytes(echo);
            int status = uri.getPath().endsWith("/conflict") ? 409 : 200;
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
