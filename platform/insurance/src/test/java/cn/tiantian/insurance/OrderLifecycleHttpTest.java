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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

/** 本地模式快速过期自动关单、人工复核审批后重新计时并自动关单的真实 HTTP 验证。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.poll=100",
            "app.ttl=2",
            "app.review-ttl=86400",
            "app.admin=test-admin-token",
            "spring.datasource.url=jdbc:h2:mem:lifecycle;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        })
class OrderLifecycleHttpTest {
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

    @Test
    void localSchedulerAutoClosesExpiredPendingWithoutTouchingIssuedOrder() throws Exception {
        UUID visitor = UUID.randomUUID();
        String issuedId = submit(visitor, null).get("id").asText();
        waitForState(visitor, issuedId, "PENDING", 5000);
        ResponseEntity<JsonNode> paid = post("/api/orders/" + issuedId + "/simulate", null,
                headers(visitor, null));
        assertEquals(200, paid.getStatusCode().value(), String.valueOf(paid.getBody()));
        assertEquals("ISSUED", paid.getBody().get("state").asText());
        String policy = paid.getBody().get("policy").asText();
        assertEquals("TT-" + issuedId, policy);

        String pendingId = submit(visitor, null).get("id").asText();
        waitForState(visitor, pendingId, "PENDING", 5000);
        long deadline = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < deadline) {
            if ("CLOSED".equals(orderById(visitor, pendingId).get("state").asText())) break;
            Thread.sleep(50);
        }
        assertEquals("CLOSED", orderById(visitor, pendingId).get("state").asText(),
                "pending order must auto-close after app.ttl");
        assertEquals(409, post("/api/orders/" + pendingId + "/simulate", null,
                headers(visitor, null)).getStatusCode().value());

        JsonNode issuedAfterExpiry = orderById(visitor, issuedId);
        assertEquals("ISSUED", issuedAfterExpiry.get("state").asText());
        assertEquals(policy, issuedAfterExpiry.get("policy").asText());
    }

    @Test
    void manualReviewSurvivesTtlUntilApprovalThenClosesAfterResetWindow() throws Exception {
        UUID visitor = UUID.randomUUID();
        String underwriting = RULES.manualReview(visitor.toString(), "harbor", 28, 1);
        JsonNode created = submit(visitor, underwriting);
        String id = created.get("id").asText();
        assertEquals("UNDERWRITING_REVIEW", created.get("state").asText());
        long initialExpires = created.get("expires").asLong();
        assertTrue(initialExpires > System.currentTimeMillis() + 86_000_000,
                "manual review deadline must use app.review-ttl, expires=" + initialExpires);

        Thread.sleep(2800);
        JsonNode stillReview = orderById(visitor, id);
        assertEquals("UNDERWRITING_REVIEW", stillReview.get("state").asText(),
                "manual review must not be auto-closed by payment ttl");
        assertEquals(initialExpires, stillReview.get("expires").asLong());

        long approveStart = System.currentTimeMillis();
        ResponseEntity<JsonNode> approved = post("/api/admin/orders/" + id + "/approve", null,
                adminHeaders());
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        assertEquals("PENDING", approved.getBody().get("state").asText());
        long resetExpires = approved.getBody().get("expires").asLong();
        assertTrue(resetExpires < initialExpires,
                "approval must reset review deadline to payment window");
        assertTrue(resetExpires >= approveStart + 1500,
                "approval must reset expiry to now + app.ttl, expires=" + resetExpires);
        assertTrue(resetExpires <= System.currentTimeMillis() + 2500,
                "approval expiry must be about now + app.ttl, expires=" + resetExpires);

        long deadline = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < deadline) {
            if ("CLOSED".equals(orderById(visitor, id).get("state").asText())) break;
            Thread.sleep(50);
        }
        assertEquals("CLOSED", orderById(visitor, id).get("state").asText(),
                "approved order must auto-close after reset payment window");
    }

    private JsonNode submit(UUID visitor, String underwritingId) {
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
        if (underwritingId != null) body.put("underwritingId", underwritingId);
        ResponseEntity<JsonNode> response = post("/api/orders", body,
                headers(visitor, UUID.randomUUID()));
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        return response.getBody();
    }

    private JsonNode orderById(UUID visitor, String id) {
        ResponseEntity<JsonNode> response = get("/api/orders", headers(visitor, null));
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

    private ResponseEntity<JsonNode> post(String path, Object body, HttpHeaders headers) {
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(String path, HttpHeaders headers) {
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }
}
