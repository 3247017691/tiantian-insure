package cn.tiantian.rule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.junit.jupiter.api.Assertions.*;

/** 通过真实 MCP SSE 协议验证规则服务的 screen 工具与边界行为。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.cloud.nacos.discovery.enabled=false",
            "server.shutdown=immediate"
        })
class RuleMcpSseTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @LocalServerPort int port;

    @Test
    void exposesScreenToolOverMcpSse() throws Exception {
        var http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        var events = new LinkedBlockingQueue<SseEvent>();
        var sseResponse = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/sse"))
                        .header("Accept", "text/event-stream")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, sseResponse.statusCode());
        var reader = new Thread(() -> readEvents(sseResponse.body(), events), "test-sse-reader");
        reader.setDaemon(true);
        reader.start();
        try {
            var endpoint = pollEvent(events, "endpoint");
            assertTrue(endpoint.data().startsWith("/mcp/message?sessionId="), endpoint.data());
            String messageUrl = "http://127.0.0.1:" + port + endpoint.data();

            post(http, messageUrl, """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"test","version":"1.0"}}}
                    """);
            var init = response(events, 1);
            assertTrue(init.has("result"), init.toString());
            post(http, messageUrl, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

            post(http, messageUrl, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}");
            var list = response(events, 2);
            boolean found = false;
            for (var tool : list.path("result").path("tools")) {
                if ("screen".equals(tool.path("name").asText())) found = true;
            }
            assertTrue(found, list.toString());

            assertEquals("演示初筛通过", screen(http, messageUrl, events, 3, 55, false));
            assertEquals("转人工复核", screen(http, messageUrl, events, 4, 56, false));
            assertEquals("转人工复核", screen(http, messageUrl, events, 5, 32, true));
            assertEquals("演示初筛通过", screen(http, messageUrl, events, 6, 18, false));
            assertEquals("演示初筛通过", screen(http, messageUrl, events, 7, 42, false));
            assertEquals("超出演示年龄范围", screen(http, messageUrl, events, 8, 17, false));
            assertEquals("超出演示年龄范围", screen(http, messageUrl, events, 9, 61, false));
            assertEquals("超出演示年龄范围", screen(http, messageUrl, events, 10, 17, true));
        } finally {
            sseResponse.body().close();
        }
    }

    private String screen(
            HttpClient http,
            String url,
            BlockingQueue<SseEvent> events,
            int id,
            int age,
            boolean admitted)
            throws Exception {
        post(http, url, "{\"jsonrpc\":\"2.0\",\"id\":" + id
                + ",\"method\":\"tools/call\",\"params\":{\"name\":\"screen\",\"arguments\":{\"age\":"
                + age + ",\"admitted\":" + admitted + "}}}");
        var response = response(events, id);
        String text = response.path("result").path("content").path(0).path("text").asText();
        return text.replace("\"", "");
    }

    private static void post(HttpClient http, String url, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertTrue(
                response.statusCode() == 200 || response.statusCode() == 202,
                response.statusCode() + " " + response.body());
    }

    private static JsonNode response(BlockingQueue<SseEvent> events, int id) throws Exception {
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

    private record SseEvent(String event, String data) {}
}
