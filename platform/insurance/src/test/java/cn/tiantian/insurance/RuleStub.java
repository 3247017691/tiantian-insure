package cn.tiantian.insurance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 轻量本机 HTTP 桩，模拟核保规则服务内部查询接口 GET /internal/underwriting/{id}。 */
final class RuleStub implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpServer server;
    private final Map<String, Map<String, Object>> records = new ConcurrentHashMap<>();

    private RuleStub(HttpServer server) {
        this.server = server;
    }

    static RuleStub start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            RuleStub stub = new RuleStub(server);
            server.createContext("/internal/underwriting/", stub::handle);
            server.start();
            return stub;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    String record(String visitorId, String productId, int age, int occupationClass,
                  String decision, long expiresAt) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("underwritingId", id);
        record.put("visitorId", visitorId);
        record.put("productId", productId);
        record.put("age", age);
        record.put("occupationClass", occupationClass);
        record.put("admitted", false);
        record.put("diseases", List.of());
        record.put("decision", decision);
        record.put("matchedRules", matchedRules(decision));
        record.put("summary", summary(decision));
        record.put("createdAt", now);
        record.put("expiresAt", expiresAt);
        records.put(id, record);
        return id;
    }

    String approved(String visitorId, String productId, int age, int occupationClass) {
        return record(visitorId, productId, age, occupationClass, "APPROVED",
                System.currentTimeMillis() + 1_800_000);
    }

    String manualReview(String visitorId, String productId, int age, int occupationClass) {
        return record(visitorId, productId, age, occupationClass, "MANUAL_REVIEW",
                System.currentTimeMillis() + 1_800_000);
    }

    String declined(String visitorId, String productId, int age, int occupationClass) {
        return record(visitorId, productId, age, occupationClass, "DECLINED",
                System.currentTimeMillis() + 1_800_000);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if (!"GET".equals(exchange.getRequestMethod())) {
                send(exchange, 405, Map.of("code", "METHOD_NOT_ALLOWED", "message", "方法不支持"));
                return;
            }
            String path = exchange.getRequestURI().getPath();
            String prefix = "/internal/underwriting/";
            String id = path.startsWith(prefix) ? path.substring(prefix.length()) : "";
            Map<String, Object> record = records.get(id);
            if (record == null) {
                send(exchange, 404, Map.of("code", "NOT_FOUND", "message", "核保记录不存在"));
            } else {
                send(exchange, 200, record);
            }
        } finally {
            exchange.close();
        }
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] out = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, out.length);
        exchange.getResponseBody().write(out);
    }

    private static List<String> matchedRules(String decision) {
        return switch (decision) {
            case "APPROVED" -> List.of("标准承保");
            case "MANUAL_REVIEW" -> List.of("既往住院史需人工复核");
            case "DECLINED" -> List.of("禁忌疾病-乙肝");
            default -> List.of();
        };
    }

    private static String summary(String decision) {
        return switch (decision) {
            case "APPROVED" -> "符合标准承保条件";
            case "MANUAL_REVIEW" -> "有既往住院史，需人工复核";
            case "DECLINED" -> "命中禁忌疾病清单";
            default -> "";
        };
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
