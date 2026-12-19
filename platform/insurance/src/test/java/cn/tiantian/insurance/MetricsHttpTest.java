package cn.tiantian.insurance;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.*;

/** 通过真实 HTTP 接口验证访问埋点幂等去重与本地定时预统计 PV/UV/DAU。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.metrics.poll=100",
            "app.poll=3600000",
            "spring.datasource.url=jdbc:h2:mem:metrics;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        })
class MetricsHttpTest {
    @Autowired TestRestTemplate http;

    @Test
    void dedupesEventsByEventIdAndAggregatesDailyStats() throws Exception {
        String today = LocalDate.now().toString();
        JsonNode baseline = metricsByDay().get(today);
        long basePv = baseline == null ? 0 : baseline.get("pv").asLong();
        long baseUv = baseline == null ? 0 : baseline.get("uv").asLong();
        long baseDau = baseline == null ? 0 : baseline.get("dau").asLong();

        UUID visitorA = UUID.randomUUID();
        UUID visitorB = UUID.randomUUID();
        UUID event1 = UUID.randomUUID();
        postEvent(visitorA, event1, true, "home");
        postEvent(visitorA, event1, true, "home"); // duplicate event id, must be ignored
        postEvent(visitorA, UUID.randomUUID(), false, "quote");
        postEvent(visitorB, UUID.randomUUID(), true, "home");

        // 3 unique events, 2 unique visitors, 2 active members (member_id non-null).
        JsonNode row = waitForMetrics(today, basePv + 3, baseUv + 2, baseDau + 2);
        assertEquals(basePv + 3, row.get("pv").asLong());
        assertEquals(baseUv + 2, row.get("uv").asLong());
        assertEquals(baseDau + 2, row.get("dau").asLong());

        // 再等待一个统计周期，重复事件不会再次抬高 PV/UV/DAU。
        Thread.sleep(250);
        JsonNode latest = metricsByDay().get(today);
        assertEquals(basePv + 3, latest.get("pv").asLong());
        assertEquals(baseUv + 2, latest.get("uv").asLong());
        assertEquals(baseDau + 2, latest.get("dau").asLong());

        // /api/metrics 按日期倒序返回最近 7 天，首行即当天汇总。
        JsonNode rows = getMetrics();
        assertTrue(rows.size() >= 1);
        assertEquals(today, rows.get(0).get("day_key").asText());
        assertTrue(rows.size() <= 7);
    }

    private void postEvent(UUID visitor, UUID eventId, boolean member, String page) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Visitor", visitor.toString());
        Map<String, Object> body = Map.of(
                "id", eventId.toString(), "page", page, "member", member);
        ResponseEntity<String> response = http.exchange("/api/events", HttpMethod.POST,
                new HttpEntity<>(body, headers), String.class);
        assertEquals(200, response.getStatusCode().value(), response.getBody());
    }

    private JsonNode getMetrics() {
        ResponseEntity<JsonNode> response = http.exchange("/api/metrics", HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        return response.getBody();
    }

    private Map<String, JsonNode> metricsByDay() {
        Map<String, JsonNode> byDay = new ConcurrentHashMap<>();
        for (JsonNode row : getMetrics()) {
            byDay.put(row.get("day_key").asText(), row);
        }
        return byDay;
    }

    private JsonNode waitForMetrics(String day, long pv, long uv, long dau) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            last = metricsByDay().get(day);
            if (last != null
                    && last.get("pv").asLong() >= pv
                    && last.get("uv").asLong() >= uv
                    && last.get("dau").asLong() >= dau) {
                return last;
            }
            Thread.sleep(50);
        }
        fail("daily metrics did not reach expected values " + pv + "/" + uv + "/" + dau + ", last=" + last);
        return last;
    }
}
