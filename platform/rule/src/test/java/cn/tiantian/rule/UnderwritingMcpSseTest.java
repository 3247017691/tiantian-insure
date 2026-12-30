package cn.tiantian.rule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

/** 通过真实 MCP SSE 协议与规则服务内部 HTTP 接口验证核保双工具与持久化行为。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.cloud.nacos.discovery.enabled=false",
            "server.shutdown=immediate",
            "app.underwriting.ttl=90"
        })
class UnderwritingMcpSseTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final StubCatalog CATALOG = StubCatalog.start();

    @DynamicPropertySource
    static void catalog(DynamicPropertyRegistry registry) {
        registry.add("app.insurance.base-url", CATALOG::baseUrl);
    }

    @AfterAll
    static void stopCatalog() {
        CATALOG.close();
    }

    @LocalServerPort int port;

    @Test
    void discoversUnderwriteScopeAndReturnsProductScope() throws Exception {
        try (var mcp = McpSession.open(port)) {
            JsonNode tools = mcp.toolDefinitions();
            List<String> names = new ArrayList<>();
            JsonNode scopeSchema = null;
            JsonNode evaluateSchema = null;
            for (JsonNode tool : tools) {
                names.add(tool.path("name").asText());
                if ("underwrite_scope".equals(tool.path("name").asText())) {
                    scopeSchema = tool.path("inputSchema").path("properties");
                }
                if ("underwrite_evaluate".equals(tool.path("name").asText())) {
                    evaluateSchema = tool.path("inputSchema").path("properties");
                }
            }
            assertEquals(2, names.size(), names.toString());
            assertTrue(names.contains("underwrite_scope"), names.toString());
            assertTrue(names.contains("underwrite_evaluate"), names.toString());
            assertFalse(names.contains("screen"), names.toString());
            assertTrue(scopeSchema != null && scopeSchema.has("productId"), String.valueOf(scopeSchema));
            assertTrue(evaluateSchema != null, "missing evaluate schema");
            for (String parameter : List.of(
                    "visitorId", "productId", "age", "occupationClass", "admitted", "diseases")) {
                assertTrue(evaluateSchema.has(parameter), evaluateSchema.toString());
            }

            ToolResult scope = mcp.call("underwrite_scope", Map.of("productId", "harbor"));
            assertFalse(scope.isError(), scope.text());
            JsonNode body = JSON.readTree(scope.text());
            assertEquals("harbor", body.get("productId").asText());
            assertEquals("晴湾住院医疗险", body.get("productName").asText());
            assertEquals(18, body.get("ageMin").asInt());
            assertEquals(60, body.get("ageMax").asInt());
            assertEquals(50, body.get("reviewAge").asInt());
            assertEquals(3, body.get("occupationMax").asInt());
            List<String> diseases = new ArrayList<>();
            body.get("tabooDiseases").forEach(d -> diseases.add(d.asText()));
            assertEquals(List.of("乙肝", "肝硬化", "恶性肿瘤", "慢性肾功能衰竭", "脑卒中", "冠心病"), diseases);
        }
    }

    @Test
    void scopeRejectsUnknownAndDisabledProducts() throws Exception {
        try (var mcp = McpSession.open(port)) {
            ToolResult unknown = mcp.call("underwrite_scope", Map.of("productId", "unknown"));
            assertTrue(unknown.isError(), unknown.text());
            assertTrue(unknown.text().contains("不存在或已下架"), unknown.text());

            CATALOG.disable("grove");
            try {
                ToolResult disabled = mcp.call("underwrite_scope", Map.of("productId", "grove"));
                assertTrue(disabled.isError(), disabled.text());
                assertTrue(disabled.text().contains("不存在或已下架"), disabled.text());
            } finally {
                CATALOG.enable("grove");
            }
        }
    }

    @Test
    void evaluatesHealthyApplicantAsApprovedAndPersistsImmutableRecord() throws Exception {
        String visitor = java.util.UUID.randomUUID().toString();
        try (var mcp = McpSession.open(port)) {
            ToolResult result = mcp.call("underwrite_evaluate", Map.of(
                    "visitorId", visitor,
                    "productId", "harbor",
                    "age", 35,
                    "occupationClass", 1,
                    "admitted", false,
                    "diseases", List.of()));
            assertFalse(result.isError(), result.text());
            JsonNode body = JSON.readTree(result.text());
            String id = body.get("underwritingId").asText();
            assertDoesNotThrow(() -> java.util.UUID.fromString(id));
            assertEquals(visitor, body.get("visitorId").asText());
            assertEquals("harbor", body.get("productId").asText());
            assertEquals(35, body.get("age").asInt());
            assertEquals(1, body.get("occupationClass").asInt());
            assertFalse(body.get("admitted").asBoolean());
            assertEquals(0, body.get("diseases").size());
            assertEquals("APPROVED", body.get("decision").asText());
            assertEquals(1, body.get("matchedRules").size());
            assertEquals("标准承保", body.get("matchedRules").path(0).asText());
            assertEquals("符合标准承保条件", body.get("summary").asText());
            long created = body.get("createdAt").asLong();
            long expires = body.get("expiresAt").asLong();
            assertTrue(created > 0);
            assertEquals(90_000L, expires - created);

            HttpResponse<String> saved = get("/internal/underwriting/" + id);
            assertEquals(200, saved.statusCode(), saved.body());
            JsonNode stored = JSON.readTree(saved.body());
            assertEquals(body, stored);
        }
    }

    @Test
    void internalEndpointReturns404ForUnknownRecord() throws Exception {
        HttpResponse<String> response = get("/internal/underwriting/" + java.util.UUID.randomUUID());
        assertEquals(404, response.statusCode(), response.body());
        JsonNode body = JSON.readTree(response.body());
        assertEquals("NOT_FOUND", body.get("code").asText());
        assertFalse(body.get("message").asText().isBlank());
    }

    record ScopeExpectation(
            String name, int ageMin, int ageMax, int reviewAge, int occupationMax, List<String> taboo) {}

    @Test
    void returnsProductSpecificScopesForAllSixProducts() throws Exception {
        Map<String, ScopeExpectation> expected = new LinkedHashMap<>();
        expected.put("harbor", new ScopeExpectation(
                "晴湾住院医疗险", 18, 60, 50, 3,
                List.of("乙肝", "肝硬化", "恶性肿瘤", "慢性肾功能衰竭", "脑卒中", "冠心病")));
        expected.put("peak", new ScopeExpectation(
                "峰岚重大疾病保险", 18, 55, 46, 3,
                List.of("恶性肿瘤", "严重心肌梗死", "脑卒中", "终末期肾病", "重型再生障碍性贫血", "渐冻症")));
        expected.put("grove", new ScopeExpectation(
                "青林定期寿险", 18, 60, 50, 3,
                List.of("恶性肿瘤", "尿毒症", "肝硬化", "严重心力衰竭", "脑卒中", "渐冻症")));
        expected.put("breeze", new ScopeExpectation(
                "微风意外伤害保险", 18, 60, 50, 3,
                List.of("癫痫", "严重心脏病", "恶性肿瘤", "精神分裂症", "帕金森病", "尿毒症")));
        expected.put("tide", new ScopeExpectation(
                "潮汐五年储蓄险", 18, 60, 56, 4,
                List.of("恶性肿瘤", "严重心力衰竭", "肝硬化", "尿毒症", "脑卒中", "重症肌无力")));
        expected.put("pine", new ScopeExpectation(
                "松年养老年金保险", 18, 55, 46, 3,
                List.of("恶性肿瘤", "脑卒中", "帕金森病", "阿尔茨海默病", "严重心力衰竭", "尿毒症")));

        try (var mcp = McpSession.open(port)) {
            for (var entry : expected.entrySet()) {
                String productId = entry.getKey();
                ScopeExpectation want = entry.getValue();
                ToolResult result = mcp.call("underwrite_scope", Map.of("productId", productId));
                assertFalse(result.isError(), result.text());
                JsonNode body = JSON.readTree(result.text());
                assertEquals(productId, body.get("productId").asText());
                assertEquals(want.name(), body.get("productName").asText(), productId);
                assertEquals(want.ageMin(), body.get("ageMin").asInt(), productId);
                assertEquals(want.ageMax(), body.get("ageMax").asInt(), productId);
                assertEquals(want.reviewAge(), body.get("reviewAge").asInt(), productId);
                assertEquals(want.occupationMax(), body.get("occupationMax").asInt(), productId);
                List<String> diseases = new ArrayList<>();
                body.get("tabooDiseases").forEach(d -> diseases.add(d.asText()));
                assertEquals(want.taboo(), diseases, productId);
            }
        }
    }

    @Test
    void evaluatesThreeStateDecisionsAtProductBoundaries() throws Exception {
        String visitor = java.util.UUID.randomUUID().toString();
        try (var mcp = McpSession.open(port)) {
            assertDecision(evaluate(mcp, visitor, "harbor", 18, 1, false, List.of()),
                    "APPROVED", "标准承保");
            assertDecision(evaluate(mcp, visitor, "harbor", 49, 1, false, List.of()),
                    "APPROVED", "标准承保");
            assertDecision(evaluate(mcp, visitor, "harbor", 50, 1, false, List.of()),
                    "MANUAL_REVIEW", "高龄需人工复核");
            assertDecision(evaluate(mcp, visitor, "harbor", 60, 1, false, List.of()),
                    "MANUAL_REVIEW", "高龄需人工复核");
            assertDecision(evaluate(mcp, visitor, "harbor", 17, 1, false, List.of()),
                    "DECLINED", "年龄超出承保范围");
            assertDecision(evaluate(mcp, visitor, "harbor", 61, 1, false, List.of()),
                    "DECLINED", "年龄超出承保范围");
            assertDecision(evaluate(mcp, visitor, "harbor", 35, 3, false, List.of()),
                    "APPROVED", "标准承保");
            assertDecision(evaluate(mcp, visitor, "harbor", 35, 4, false, List.of()),
                    "DECLINED", "职业等级超出承保范围");
            assertDecision(evaluate(mcp, visitor, "harbor", 35, 1, true, List.of()),
                    "MANUAL_REVIEW", "既往住院史需人工复核");
            assertDecision(evaluate(mcp, visitor, "harbor", 35, 1, false, List.of("乙肝")),
                    "DECLINED", "禁忌疾病-乙肝");
            assertDecision(evaluate(mcp, visitor, "harbor", 35, 1, false, List.of("高血压")),
                    "APPROVED", "标准承保");
            assertDecision(evaluate(mcp, visitor, "harbor", 35, 1, false, List.of("高血压", "肝硬化")),
                    "DECLINED", "禁忌疾病-肝硬化");
            assertDecision(evaluate(mcp, visitor, "harbor", 35, 1, false, List.of("糖尿病", "冠心病")),
                    "DECLINED", "禁忌疾病-冠心病");

            JsonNode priority = evaluate(mcp, visitor, "harbor", 17, 4, true, List.of("乙肝"));
            assertDecision(priority, "DECLINED", "禁忌疾病-乙肝");
            assertEquals("命中禁忌疾病：乙肝", priority.get("summary").asText());

            assertDecision(evaluate(mcp, visitor, "peak", 45, 1, false, List.of()),
                    "APPROVED", "标准承保");
            assertDecision(evaluate(mcp, visitor, "peak", 46, 1, false, List.of()),
                    "MANUAL_REVIEW", "高龄需人工复核");
            assertDecision(evaluate(mcp, visitor, "peak", 56, 1, false, List.of()),
                    "DECLINED", "年龄超出承保范围");
            assertDecision(evaluate(mcp, visitor, "peak", 30, 1, false, List.of("渐冻症")),
                    "DECLINED", "禁忌疾病-渐冻症");
            assertDecision(evaluate(mcp, visitor, "grove", 30, 1, false, List.of("尿毒症")),
                    "DECLINED", "禁忌疾病-尿毒症");
            assertDecision(evaluate(mcp, visitor, "breeze", 30, 1, false, List.of("癫痫")),
                    "DECLINED", "禁忌疾病-癫痫");
            assertDecision(evaluate(mcp, visitor, "tide", 30, 4, false, List.of()),
                    "APPROVED", "标准承保");
            assertDecision(evaluate(mcp, visitor, "tide", 55, 1, false, List.of()),
                    "APPROVED", "标准承保");
            assertDecision(evaluate(mcp, visitor, "tide", 56, 1, false, List.of()),
                    "MANUAL_REVIEW", "高龄需人工复核");
            assertDecision(evaluate(mcp, visitor, "pine", 45, 1, false, List.of()),
                    "APPROVED", "标准承保");
            assertDecision(evaluate(mcp, visitor, "pine", 46, 1, false, List.of()),
                    "MANUAL_REVIEW", "高龄需人工复核");
            assertDecision(evaluate(mcp, visitor, "pine", 30, 1, false, List.of("阿尔茨海默病")),
                    "DECLINED", "禁忌疾病-阿尔茨海默病");

            JsonNode declined = evaluate(
                    mcp, visitor, "harbor", 52, 4, true, List.of("高血压", "乙肝", "乙肝"));
            assertEquals("DECLINED", declined.get("decision").asText());
            assertEquals(2, declined.get("diseases").size());
            assertEquals("高血压", declined.get("diseases").path(0).asText());
            assertEquals("乙肝", declined.get("diseases").path(1).asText());
            HttpResponse<String> saved = get(
                    "/internal/underwriting/" + declined.get("underwritingId").asText());
            assertEquals(200, saved.statusCode(), saved.body());
            assertEquals(declined, JSON.readTree(saved.body()));
        }
    }

    @Test
    void everyProductHonorsItsDeclaredScopeBoundariesAndDiseaseList() throws Exception {
        String visitor = java.util.UUID.randomUUID().toString();
        try (var mcp = McpSession.open(port)) {
            for (String productId : List.of("harbor", "peak", "grove", "breeze", "tide", "pine")) {
                ToolResult scopeResult = mcp.call("underwrite_scope", Map.of("productId", productId));
                assertFalse(scopeResult.isError(), scopeResult.text());
                JsonNode scope = JSON.readTree(scopeResult.text());
                int ageMin = scope.get("ageMin").asInt();
                int ageMax = scope.get("ageMax").asInt();
                int reviewAge = scope.get("reviewAge").asInt();
                int occupationMax = scope.get("occupationMax").asInt();
                List<String> taboo = new ArrayList<>();
                scope.get("tabooDiseases").forEach(d -> taboo.add(d.asText()));
                assertTrue(reviewAge > ageMin && reviewAge <= ageMax, productId);

                assertDecision(evaluate(mcp, visitor, productId, ageMin, 1, false, List.of()),
                        "APPROVED", "标准承保");
                assertDecision(evaluate(mcp, visitor, productId, ageMin - 1, 1, false, List.of()),
                        "DECLINED", "年龄超出承保范围");
                assertDecision(evaluate(mcp, visitor, productId, ageMax + 1, 1, false, List.of()),
                        "DECLINED", "年龄超出承保范围");
                assertDecision(evaluate(mcp, visitor, productId, reviewAge - 1, 1, false, List.of()),
                        "APPROVED", "标准承保");
                assertDecision(evaluate(mcp, visitor, productId, reviewAge, 1, false, List.of()),
                        "MANUAL_REVIEW", "高龄需人工复核");
                assertDecision(evaluate(mcp, visitor, productId, ageMax, 1, false, List.of()),
                        "MANUAL_REVIEW", "高龄需人工复核");
                assertDecision(evaluate(mcp, visitor, productId, ageMin, occupationMax, false, List.of()),
                        "APPROVED", "标准承保");
                if (occupationMax < 4) {
                    assertDecision(
                            evaluate(mcp, visitor, productId, ageMin, occupationMax + 1, false, List.of()),
                            "DECLINED", "职业等级超出承保范围");
                }
                assertDecision(evaluate(mcp, visitor, productId, ageMin, 1, true, List.of()),
                        "MANUAL_REVIEW", "既往住院史需人工复核");
                for (String disease : taboo) {
                    assertDecision(
                            evaluate(mcp, visitor, productId, ageMin, 1, false, List.of("高血压", disease)),
                            "DECLINED", "禁忌疾病-" + disease);
                }
                assertDecision(evaluate(mcp, visitor, productId, ageMin, 1, false, List.of("高血压")),
                        "APPROVED", "标准承保");
            }
        }
    }

    @Test
    void evaluateRejectsProductsAndInvalidInputs() throws Exception {
        String visitor = java.util.UUID.randomUUID().toString();
        try (var mcp = McpSession.open(port)) {
            ToolResult unknown = mcp.call(
                    "underwrite_evaluate", evaluateArgs(visitor, "unknown", 35, 1, false, List.of()));
            assertTrue(unknown.isError(), unknown.text());
            assertTrue(unknown.text().contains("不存在或已下架"), unknown.text());

            CATALOG.disable("breeze");
            try {
                ToolResult disabled = mcp.call(
                        "underwrite_evaluate", evaluateArgs(visitor, "breeze", 35, 1, false, List.of()));
                assertTrue(disabled.isError(), disabled.text());
                assertTrue(disabled.text().contains("不存在或已下架"), disabled.text());
            } finally {
                CATALOG.enable("breeze");
            }

            ToolResult badVisitor = mcp.call(
                    "underwrite_evaluate", evaluateArgs("not-a-uuid", "harbor", 35, 1, false, List.of()));
            assertTrue(badVisitor.isError(), badVisitor.text());
            assertTrue(badVisitor.text().contains("UUID"), badVisitor.text());

            ToolResult negativeAge = mcp.call(
                    "underwrite_evaluate", evaluateArgs(visitor, "harbor", -1, 1, false, List.of()));
            assertTrue(negativeAge.isError(), negativeAge.text());
            assertTrue(negativeAge.text().contains("年龄"), negativeAge.text());

            ToolResult hugeAge = mcp.call(
                    "underwrite_evaluate", evaluateArgs(visitor, "harbor", 130, 1, false, List.of()));
            assertTrue(hugeAge.isError(), hugeAge.text());
            assertTrue(hugeAge.text().contains("年龄"), hugeAge.text());

            ToolResult zeroOccupation = mcp.call(
                    "underwrite_evaluate", evaluateArgs(visitor, "harbor", 35, 0, false, List.of()));
            assertTrue(zeroOccupation.isError(), zeroOccupation.text());
            assertTrue(zeroOccupation.text().contains("职业等级"), zeroOccupation.text());

            ToolResult highOccupation = mcp.call(
                    "underwrite_evaluate", evaluateArgs(visitor, "harbor", 35, 5, false, List.of()));
            assertTrue(highOccupation.isError(), highOccupation.text());
            assertTrue(highOccupation.text().contains("职业等级"), highOccupation.text());

            ToolResult badDisease = mcp.call(
                    "underwrite_evaluate",
                    evaluateArgs(visitor, "harbor", 35, 1, false, List.of("乙肝|肝硬化")));
            assertTrue(badDisease.isError(), badDisease.text());
            assertTrue(badDisease.text().contains("疾病"), badDisease.text());

            Map<String, Object> missingAge = evaluateArgs(visitor, "harbor", 35, 1, false, List.of());
            missingAge.remove("age");
            ToolResult missing = mcp.call("underwrite_evaluate", missingAge);
            assertTrue(missing.isError(), missing.text());
            assertFalse(missing.text().isBlank());

            Map<String, Object> omittedDiseases = evaluateArgs(visitor, "harbor", 35, 1, false, List.of());
            omittedDiseases.remove("diseases");
            ToolResult defaulted = mcp.call("underwrite_evaluate", omittedDiseases);
            assertFalse(defaulted.isError(), defaulted.text());
            assertEquals("APPROVED", JSON.readTree(defaulted.text()).get("decision").asText());
        }
    }

    private static Map<String, Object> evaluateArgs(
            String visitorId,
            String productId,
            int age,
            int occupationClass,
            boolean admitted,
            List<String> diseases) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("visitorId", visitorId);
        args.put("productId", productId);
        args.put("age", age);
        args.put("occupationClass", occupationClass);
        args.put("admitted", admitted);
        args.put("diseases", diseases);
        return args;
    }

    private JsonNode evaluate(
            McpSession mcp,
            String visitor,
            String product,
            int age,
            int occupationClass,
            boolean admitted,
            List<String> diseases)
            throws Exception {
        ToolResult result = mcp.call(
                "underwrite_evaluate",
                evaluateArgs(visitor, product, age, occupationClass, admitted, diseases));
        assertFalse(result.isError(), result.text());
        return JSON.readTree(result.text());
    }

    private static void assertDecision(JsonNode body, String decision, String expectedRule) {
        assertEquals(decision, body.get("decision").asText(), body.toString());
        assertEquals(1, body.get("matchedRules").size(), body.toString());
        assertEquals(expectedRule, body.get("matchedRules").path(0).asText(), body.toString());
        assertFalse(body.get("summary").asText().isBlank(), body.toString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        var http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    record ToolResult(boolean isError, String text) {}

    record SseEvent(String event, String data) {}

    static final class McpSession implements AutoCloseable {
        private final HttpClient http;
        private final HttpResponse<InputStream> sse;
        private final BlockingQueue<SseEvent> events;
        private final String messageUrl;
        private final AtomicInteger ids = new AtomicInteger(2);

        private McpSession(
                HttpClient http,
                HttpResponse<InputStream> sse,
                BlockingQueue<SseEvent> events,
                String messageUrl) {
            this.http = http;
            this.sse = sse;
            this.events = events;
            this.messageUrl = messageUrl;
        }

        static McpSession open(int port) throws Exception {
            var http = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            var events = new LinkedBlockingQueue<SseEvent>();
            var sse = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/sse"))
                            .header("Accept", "text/event-stream")
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            assertEquals(200, sse.statusCode());
            var reader = new Thread(() -> readEvents(sse.body(), events), "test-sse-reader");
            reader.setDaemon(true);
            reader.start();
            var endpoint = pollEvent(events, "endpoint");
            assertTrue(endpoint.data().startsWith("/mcp/message?sessionId="), endpoint.data());
            var session = new McpSession(
                    http, sse, events, "http://127.0.0.1:" + port + endpoint.data());
            session.post("""
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"test","version":"1.0"}}}
                    """);
            var init = session.response(1);
            assertTrue(init.has("result"), init.toString());
            session.post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            return session;
        }

        JsonNode toolDefinitions() throws Exception {
            int id = ids.getAndIncrement();
            post("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/list\",\"params\":{}}");
            JsonNode response = response(id);
            assertTrue(response.has("result"), response.toString());
            return response.path("result").path("tools");
        }

        ToolResult call(String tool, Map<String, Object> arguments) throws Exception {
            int id = ids.getAndIncrement();
            ObjectNode request = JSON.createObjectNode();
            request.put("jsonrpc", "2.0");
            request.put("id", id);
            request.put("method", "tools/call");
            ObjectNode params = request.putObject("params");
            params.put("name", tool);
            params.set("arguments", JSON.valueToTree(arguments));
            post(JSON.writeValueAsString(request));
            JsonNode response = response(id);
            if (response.has("error")) {
                return new ToolResult(true, response.path("error").path("message").asText());
            }
            assertTrue(response.has("result"), response.toString());
            JsonNode result = response.path("result");
            boolean isError = result.path("isError").asBoolean(false);
            String text = result.path("content").path(0).path("text").asText("");
            return new ToolResult(isError, text);
        }

        private void post(String body) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(messageUrl))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertTrue(
                    response.statusCode() == 200 || response.statusCode() == 202,
                    response.statusCode() + " " + response.body());
        }

        private JsonNode response(int id) throws Exception {
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < deadline) {
                var event = events.poll(1, TimeUnit.SECONDS);
                if (event == null) continue;
                if (!"message".equals(event.event()) || event.data().isBlank()) continue;
                var node = JSON.readTree(event.data());
                if (node.has("id") && node.get("id").asInt() == id) return node;
            }
            fail("未收到 MCP 响应 id=" + id);
            return null;
        }

        @Override
        public void close() throws Exception {
            sse.body().close();
        }
    }

    private static SseEvent pollEvent(BlockingQueue<SseEvent> events, String name) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            var event = events.poll(1, TimeUnit.SECONDS);
            if (event != null && name.equals(event.event())) return event;
        }
        fail("未收到 SSE 事件 " + name);
        return null;
    }

    private static void readEvents(InputStream body, BlockingQueue<SseEvent> events) {
        try (var reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String event = null;
            StringBuilder data = null;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (event != null || data != null) {
                        events.put(new SseEvent(
                                event == null ? "message" : event,
                                data == null ? "" : data.toString()));
                    }
                    event = null;
                    data = null;
                } else if (line.startsWith("event:")) {
                    event = line.substring("event:".length()).trim();
                } else if (line.startsWith("data:")) {
                    String value = line.substring("data:".length());
                    if (value.startsWith(" ")) value = value.substring(1);
                    if (data == null) data = new StringBuilder();
                    else data.append('\n');
                    data.append(value);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** 轻量保险产品目录桩服务，模拟 GET /api/products/{id} 的 200/404 语义。 */
    static final class StubCatalog implements AutoCloseable {
        private final HttpServer server;
        private final Map<String, String> products = new ConcurrentHashMap<>();

        private StubCatalog(HttpServer server) {
            this.server = server;
        }

        static StubCatalog start() {
            try {
                var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                var stub = new StubCatalog(server);
                stub.products.putAll(Map.of(
                        "harbor", "晴湾住院医疗险",
                        "peak", "峰岚重大疾病保险",
                        "grove", "青林定期寿险",
                        "breeze", "微风意外伤害保险",
                        "tide", "潮汐五年储蓄险",
                        "pine", "松年养老年金保险"));
                server.createContext("/api/products/", stub::handle);
                server.start();
                return stub;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void disable(String productId) {
            products.remove(productId);
        }

        void enable(String productId) {
            products.put(productId, nameOf(productId));
        }

        private static String nameOf(String productId) {
            return switch (productId) {
                case "harbor" -> "晴湾住院医疗险";
                case "peak" -> "峰岚重大疾病保险";
                case "grove" -> "青林定期寿险";
                case "breeze" -> "微风意外伤害保险";
                case "tide" -> "潮汐五年储蓄险";
                case "pine" -> "松年养老年金保险";
                default -> throw new IllegalArgumentException(productId);
            };
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String id = path.substring("/api/products/".length());
            String name = products.get(id);
            if (!"GET".equals(exchange.getRequestMethod()) || name == null) {
                byte[] out = JSON.writeValueAsBytes(
                        Map.of("code", "NOT_FOUND", "message", "产品不存在或已下架"));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(404, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("id", id);
            body.put("name", name);
            body.put("enabled", true);
            body.put("underwritingPack", id);
            byte[] out = JSON.writeValueAsBytes(body);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
