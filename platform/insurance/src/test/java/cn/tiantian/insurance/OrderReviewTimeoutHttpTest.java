package cn.tiantian.insurance;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

/** 短复核期限下验证 UNDERWRITING_REVIEW 超时关单、审批拒绝过期/已关单据。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.poll=100",
            "app.ttl=900",
            "app.review-ttl=1",
            "app.admin=test-admin-token",
            "spring.datasource.url=jdbc:h2:mem:reviewtimeout;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        })
class OrderReviewTimeoutHttpTest {
    private static final String ADMIN = "test-admin-token";
    private static final RuleStub RULES = RuleStub.start();

    @DynamicPropertySource
    static void ruleService(DynamicPropertyRegistry properties) {
        properties.add("app.rule.base-url", RULES::baseUrl);
    }

    @AfterAll
    static void stopRules() {
        RULES.close();
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate db;

    @Test
    void localSchedulerAutoClosesExpiredManualReviewOrder() throws Exception {
        UUID visitor = UUID.randomUUID();
        String underwriting = RULES.manualReview(visitor.toString(), "harbor", 28, 1);
        long before = System.currentTimeMillis();
        ResponseEntity<JsonNode> response = submit(visitor, underwriting);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode created = response.getBody();
        assertNotNull(created);
        String id = created.get("id").asText();
        assertEquals("UNDERWRITING_REVIEW", created.get("state").asText());
        long expires = created.get("expires").asLong();
        assertTrue(expires >= before + 500, "review deadline should use app.review-ttl, expires=" + expires);
        assertTrue(expires <= System.currentTimeMillis() + 2500,
                "review deadline should be about now + app.review-ttl, expires=" + expires);

        waitForState(visitor, id, "CLOSED", 8000);
        assertEquals(409, post("/api/admin/orders/" + id + "/approve", adminHeaders())
                .getStatusCode().value());
        assertEquals(409, post("/api/admin/orders/" + id + "/reject", adminHeaders())
                .getStatusCode().value());
        assertEquals(409, post("/api/orders/" + id + "/simulate", headers(visitor, null))
                .getStatusCode().value());
    }

    @Test
    void approveRejectsExpiredReviewEvenBeforeCompensationRuns() {
        UUID visitor = UUID.randomUUID();
        String underwriting = RULES.manualReview(visitor.toString(), "harbor", 28, 1);
        ResponseEntity<JsonNode> response = submit(visitor, underwriting);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        String id = response.getBody().get("id").asText();
        db.update("UPDATE application_order SET expires=0 WHERE id=?", id);

        ResponseEntity<JsonNode> approved = post("/api/admin/orders/" + id + "/approve", adminHeaders());
        assertEquals(409, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("CONFLICT", approved.getBody().get("code").asText());
        assertEquals("CLOSED", orderById(visitor, id).get("state").asText());
    }

    @Test
    void approveBeforeReviewDeadlineResetsPaymentWindow() {
        UUID visitor = UUID.randomUUID();
        String underwriting = RULES.manualReview(visitor.toString(), "harbor", 28, 1);
        ResponseEntity<JsonNode> response = submit(visitor, underwriting);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        String id = response.getBody().get("id").asText();

        long before = System.currentTimeMillis();
        ResponseEntity<JsonNode> approved = post("/api/admin/orders/" + id + "/approve", adminHeaders());
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("PENDING", approved.getBody().get("state").asText());
        long expires = approved.getBody().get("expires").asLong();
        assertTrue(expires >= before + 890_000,
                "approval should reset payment window to now + app.ttl, expires=" + expires);
    }

    private ResponseEntity<JsonNode> submit(UUID visitor, String underwritingId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("product", "harbor");
        body.put("planId", "harbor-basic");
        body.put("age", 28);
        body.put("gender", "MALE");
        body.put("occupationClass", 1);
        body.put("socialInsurance", true);
        body.put("coveragePeriod", 1);
        body.put("paymentPeriod", 1);
        body.put("amount", 300000);
        body.put("underwritingId", underwritingId);
        return post("/api/orders", body, headers(visitor, UUID.randomUUID()));
    }

    private JsonNode orderById(UUID visitor, String id) {
        ResponseEntity<JsonNode> response = http.exchange(
                "/api/orders", HttpMethod.GET, new HttpEntity<>(headers(visitor, null)), JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        for (JsonNode order : response.getBody()) {
            if (id.equals(order.path("id").asText())) return order;
        }
        fail("order " + id + " not found in " + response.getBody());
        return null;
    }

    private JsonNode waitForState(UUID visitor, String id, String state, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            last = orderById(visitor, id);
            if (state.equals(last.get("state").asText())) return last;
            Thread.sleep(50);
        }
        fail("order " + id + " did not reach " + state + ", last=" + last);
        return last;
    }

    private HttpHeaders headers(UUID visitor, UUID key) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (visitor != null) headers.set("X-Visitor", visitor.toString());
        if (key != null) headers.set("Idempotency-Key", key.toString());
        return headers;
    }

    private HttpHeaders adminHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Admin", ADMIN);
        return headers;
    }

    private ResponseEntity<JsonNode> post(String path, HttpHeaders headers) {
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(null, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(String path, Object body, HttpHeaders headers) {
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }
}
