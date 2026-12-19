package cn.tiantian.insurance;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

/** 通过保险服务真实 HTTP 接口验证核保联动投保单、人工复核与不可变锁价快照。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.poll=100",
            "app.ttl=900",
            "app.admin=test-admin-token",
            "spring.datasource.url=jdbc:h2:mem:orders;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        })
class OrderUnderwritingHttpTest {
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
    void submitWithoutUnderwritingCreatesQueuedOrderWithLockedSnapshotAndCanBePaid() throws Exception {
        UUID visitor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        ResponseEntity<JsonNode> response = submit(visitor, key, quoteBody(null), null);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode order = response.getBody();
        assertNotNull(order);
        String id = order.get("id").asText();
        assertEquals("晴湾住院医疗险", order.get("title").asText());
        assertEquals("QUEUED", order.get("state").asText());
        assertMoney("360.00", order.get("premium"));
        assertTrue(order.get("expires").asLong() > System.currentTimeMillis());
        assertTrue(order.get("policy").isNull());

        JsonNode snapshot = order.get("snapshot");
        assertNotNull(snapshot);
        assertEquals(1, snapshot.get("version").asInt());
        assertTrue(snapshot.get("capturedAt").asLong() > 0);
        assertEquals("harbor", snapshot.get("product").get("id").asText());
        assertEquals("晴湾住院医疗险", snapshot.get("product").get("name").asText());
        assertEquals("HEALTH", snapshot.get("product").get("kind").asText());
        assertEquals("PROTECTION", snapshot.get("product").get("category").asText());
        assertEquals("harbor-basic", snapshot.get("plan").get("id").asText());
        assertEquals("基础版", snapshot.get("plan").get("name").asText());
        assertEquals("PROTECTION", snapshot.get("plan").get("strategy").asText());
        assertMoney("0.0010", snapshot.get("plan").get("rate"));
        assertEquals(30, snapshot.get("plan").get("waitDays").asInt());
        assertMoney("1000", snapshot.get("plan").get("deductible"));
        assertMoney("360.00", snapshot.get("premium"));
        assertMoney("1.2", snapshot.get("totalFactor"));
        assertTrue(snapshot.get("maturity").isNull());
        assertEquals(6, snapshot.get("factors").size());
        assertEquals(2, snapshot.get("coverages").size());
        assertEquals("住院医疗费用报销", snapshot.get("coverages").get(0).get("name").asText());
        assertMoney("240000", snapshot.get("coverages").get(0).get("benefitAmount"));
        assertEquals(30, snapshot.get("coverages").get(0).get("waitDays").asInt());
        assertMoney("1000", snapshot.get("coverages").get(0).get("deductible"));
        assertEquals(0, snapshot.get("benefitSchedule").size());
        assertTrue(snapshot.get("underwriting").isNull());
        assertEquals("harbor", snapshot.get("params").get("product").asText());
        assertEquals("harbor-basic", snapshot.get("params").get("planId").asText());
        assertEquals(28, snapshot.get("params").get("age").asInt());
        assertEquals("MALE", snapshot.get("params").get("gender").asText());
        assertEquals(1, snapshot.get("params").get("occupationClass").asInt());
        assertTrue(snapshot.get("params").get("socialInsurance").asBoolean());
        assertEquals(1, snapshot.get("params").get("coveragePeriod").asInt());
        assertEquals(1, snapshot.get("params").get("paymentPeriod").asInt());
        assertEquals(300000, snapshot.get("params").get("amount").asInt());

        JsonNode pending = waitForState(visitor, id, "PENDING");
        assertEquals("PENDING", pending.get("state").asText());
        assertEquals(snapshot, pending.get("snapshot"));

        ResponseEntity<JsonNode> paid = post("/api/orders/" + id + "/simulate", null,
                headers(visitor, null, null));
        assertEquals(200, paid.getStatusCode().value(), String.valueOf(paid.getBody()));
        JsonNode issued = paid.getBody();
        assertNotNull(issued);
        assertEquals("ISSUED", issued.get("state").asText());
        assertEquals("TT-" + id, issued.get("policy").asText());
        assertMoney("360.00", issued.get("premium"));
        assertEquals(snapshot, issued.get("snapshot"));

        ResponseEntity<JsonNode> again = post("/api/orders/" + id + "/simulate", null,
                headers(visitor, null, null));
        assertEquals(200, again.getStatusCode().value());
        assertEquals("TT-" + id, again.getBody().get("policy").asText());
        assertEquals("ISSUED", again.getBody().get("state").asText());
    }

    @Test
    void savingsOrderSnapshotStoresBenefitScheduleAndMaturity() {
        UUID visitor = UUID.randomUUID();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("product", "tide");
        body.put("planId", "tide-standard");
        body.put("age", 26);
        body.put("gender", "MALE");
        body.put("occupationClass", 1);
        body.put("socialInsurance", true);
        body.put("coveragePeriod", 5);
        body.put("paymentPeriod", 5);
        body.put("amount", 10000);
        ResponseEntity<JsonNode> response = submit(visitor, UUID.randomUUID(), body, null);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode snapshot = response.getBody().get("snapshot");
        assertNotNull(snapshot);
        assertEquals("ANNUITY", snapshot.get("product").get("kind").asText());
        assertEquals("SAVINGS", snapshot.get("product").get("category").asText());
        assertEquals("tide-standard", snapshot.get("plan").get("id").asText());
        assertEquals("SAVINGS", snapshot.get("plan").get("strategy").asText());
        assertMoney("0.018", snapshot.get("plan").get("rate"));
        assertMoney("10000.00", snapshot.get("premium"));
        assertMoney("52765.68", snapshot.get("maturity"));
        assertEquals(5, snapshot.get("benefitSchedule").size());
        JsonNode last = snapshot.get("benefitSchedule").get(4);
        assertEquals(5, last.get("year").asInt());
        assertMoney("52765.68", last.get("accumulatedValue"));
        assertMoney("52765.68", last.get("maturityBenefit"));
        assertEquals(2, snapshot.get("coverages").size());
        assertEquals(6, snapshot.get("factors").size());
        assertTrue(snapshot.get("underwriting").isNull());
    }

    @Test
    void approvedUnderwritingCreatesQueuedOrderWithReferenceAndIsIdempotent() throws Exception {
        UUID visitor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        String underwriting = RULES.approved(visitor.toString(), "harbor", 28, 1);
        Map<String, Object> body = quoteBody(underwriting);
        ResponseEntity<JsonNode> response = submit(visitor, key, body, null);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode order = response.getBody();
        assertNotNull(order);
        assertEquals("QUEUED", order.get("state").asText());
        String id = order.get("id").asText();
        JsonNode reference = order.get("snapshot").get("underwriting");
        assertNotNull(reference);
        assertEquals(underwriting, reference.get("underwritingId").asText());
        assertEquals(visitor.toString(), reference.get("visitorId").asText());
        assertEquals("harbor", reference.get("productId").asText());
        assertEquals(28, reference.get("age").asInt());
        assertEquals(1, reference.get("occupationClass").asInt());
        assertFalse(reference.get("admitted").asBoolean());
        assertEquals(0, reference.get("diseases").size());
        assertEquals("APPROVED", reference.get("decision").asText());
        assertEquals("标准承保", reference.get("matchedRules").get(0).asText());
        assertEquals("符合标准承保条件", reference.get("summary").asText());
        assertTrue(reference.get("createdAt").asLong() > 0);
        assertTrue(reference.get("expiresAt").asLong() > System.currentTimeMillis());

        JsonNode pending = waitForState(visitor, id, "PENDING");
        assertEquals("PENDING", pending.get("state").asText());
        assertEquals(underwriting, pending.get("snapshot").get("underwriting").get("underwritingId").asText());

        ResponseEntity<JsonNode> replay = submit(visitor, key, body, null);
        assertEquals(202, replay.getStatusCode().value());
        assertEquals(id, replay.getBody().get("id").asText());

        ResponseEntity<JsonNode> paid = post("/api/orders/" + id + "/simulate", null,
                headers(visitor, null, null));
        assertEquals(200, paid.getStatusCode().value(), String.valueOf(paid.getBody()));
        assertEquals("ISSUED", paid.getBody().get("state").asText());
        assertEquals("TT-" + id, paid.getBody().get("policy").asText());
        assertEquals(underwriting,
                paid.getBody().get("snapshot").get("underwriting").get("underwritingId").asText());

        ResponseEntity<JsonNode> replayAfterPaid = submit(visitor, key, body, null);
        assertEquals(202, replayAfterPaid.getStatusCode().value());
        assertEquals(id, replayAfterPaid.getBody().get("id").asText());
        assertEquals("ISSUED", replayAfterPaid.getBody().get("state").asText());
        assertEquals("TT-" + id, replayAfterPaid.getBody().get("policy").asText());
    }

    @Test
    void declinedUnderwritingIsRejectedWithoutCreatingOrder() {
        UUID visitor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        String underwriting = RULES.declined(visitor.toString(), "harbor", 28, 1);
        ResponseEntity<JsonNode> response = submit(visitor, key, quoteBody(underwriting), null);
        assertEquals(422, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertEquals("UNPROCESSABLE_ENTITY", response.getBody().get("code").asText());
        assertTrue(response.getBody().get("message").asText().contains("拒保"));
        assertTrue(get("/api/orders", headers(visitor, null, null)).getBody().isEmpty());

        // 被拒保拦截不占用幂等请求号，也不留下投保单。
        String approved = RULES.approved(visitor.toString(), "harbor", 28, 1);
        ResponseEntity<JsonNode> accepted = submit(visitor, key, quoteBody(approved), null);
        assertEquals(202, accepted.getStatusCode().value(), String.valueOf(accepted.getBody()));
        assertEquals(1, get("/api/orders", headers(visitor, null, null)).getBody().size());
    }

    @Test
    void underwritingValidationRejectsMissingCrossVisitorExpiredAndMismatchedContext() {
        UUID visitor = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        assertSubmitRejected(visitor, quoteBody(UUID.randomUUID().toString()), 422, "不存在");
        assertSubmitRejected(visitor, quoteBody("not-a-uuid"), 400, "编号");

        String crossVisitor = RULES.approved(other.toString(), "harbor", 28, 1);
        assertSubmitRejected(visitor, quoteBody(crossVisitor), 422, "访客");

        String expired = RULES.record(visitor.toString(), "harbor", 28, 1, "APPROVED",
                System.currentTimeMillis() - 1);
        assertSubmitRejected(visitor, quoteBody(expired), 422, "过期");

        String wrongProduct = RULES.approved(visitor.toString(), "grove", 28, 1);
        assertSubmitRejected(visitor, quoteBody(wrongProduct), 422, "产品");

        String wrongAge = RULES.approved(visitor.toString(), "harbor", 30, 1);
        assertSubmitRejected(visitor, quoteBody(wrongAge), 422, "年龄");

        String wrongOccupation = RULES.approved(visitor.toString(), "harbor", 28, 2);
        assertSubmitRejected(visitor, quoteBody(wrongOccupation), 422, "职业");

        Map<String, Object> blankId = quoteBody("  ");
        assertSubmitRejected(visitor, blankId, 400, "编号");
        assertTrue(get("/api/orders", headers(visitor, null, null)).getBody().isEmpty());
    }

    @Test
    void manualReviewOrderBlocksPaymentUntilAdminApproves() throws Exception {
        UUID visitor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        String underwriting = RULES.manualReview(visitor.toString(), "harbor", 28, 1);
        ResponseEntity<JsonNode> response = submit(visitor, key, quoteBody(underwriting), null);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode order = response.getBody();
        assertNotNull(order);
        String id = order.get("id").asText();
        assertEquals("UNDERWRITING_REVIEW", order.get("state").asText());
        assertMoney("360.00", order.get("premium"));
        JsonNode reference = order.get("snapshot").get("underwriting");
        assertEquals("MANUAL_REVIEW", reference.get("decision").asText());
        assertEquals("既往住院史需人工复核", reference.get("matchedRules").get(0).asText());
        assertEquals("有既往住院史，需人工复核", reference.get("summary").asText());
        assertEquals("UNDERWRITING_REVIEW", waitForState(visitor, id, "UNDERWRITING_REVIEW").get("state").asText());

        assertEquals(409, post("/api/orders/" + id + "/simulate", null,
                headers(visitor, null, null)).getStatusCode().value());

        // 管理接口必须携带合法 X-Admin。
        assertEquals(403, get("/api/admin/orders?state=UNDERWRITING_REVIEW",
                headers(null, null, null)).getStatusCode().value());
        assertEquals(403, get("/api/admin/orders?state=UNDERWRITING_REVIEW",
                headers(null, null, "wrong-token")).getStatusCode().value());
        assertEquals(403, post("/api/admin/orders/" + id + "/approve", null,
                headers(null, null, null)).getStatusCode().value());
        assertEquals(403, post("/api/admin/orders/" + id + "/approve", null,
                headers(null, null, "wrong-token")).getStatusCode().value());
        assertEquals(403, post("/api/admin/orders/" + id + "/reject", null,
                headers(null, null, "wrong-token")).getStatusCode().value());

        ResponseEntity<JsonNode> reviewList = get("/api/admin/orders?state=UNDERWRITING_REVIEW",
                headers(null, null, ADMIN));
        assertEquals(200, reviewList.getStatusCode().value(), String.valueOf(reviewList.getBody()));
        JsonNode listed = findOrder(reviewList.getBody(), id);
        assertNotNull(listed);
        assertEquals("UNDERWRITING_REVIEW", listed.get("state").asText());
        assertEquals(underwriting, listed.get("snapshot").get("underwriting").get("underwritingId").asText());
        for (JsonNode item : reviewList.getBody()) {
            assertEquals("UNDERWRITING_REVIEW", item.get("state").asText());
        }
        assertEquals(400, get("/api/admin/orders?state=UNKNOWN",
                headers(null, null, ADMIN)).getStatusCode().value());

        long approveStart = System.currentTimeMillis();
        ResponseEntity<JsonNode> approved = post("/api/admin/orders/" + id + "/approve", null,
                headers(null, null, ADMIN));
        assertEquals(200, approved.getStatusCode().value(), String.valueOf(approved.getBody()));
        JsonNode approvedOrder = approved.getBody();
        assertNotNull(approvedOrder);
        assertEquals("PENDING", approvedOrder.get("state").asText());
        long expires = approvedOrder.get("expires").asLong();
        assertTrue(expires >= approveStart + 890_000,
                "approval should reset payment window to now + ttl, expires=" + expires);
        assertTrue(expires <= System.currentTimeMillis() + 900_000 + 10_000);
        assertEquals(underwriting,
                approvedOrder.get("snapshot").get("underwriting").get("underwritingId").asText());
        assertTrue(findOrder(get("/api/admin/orders?state=UNDERWRITING_REVIEW",
                headers(null, null, ADMIN)).getBody(), id) == null);
        assertNotNull(findOrder(get("/api/admin/orders?state=PENDING",
                headers(null, null, ADMIN)).getBody(), id));

        // 已离开待人工核保状态后再次审批属于非法流转。
        assertEquals(409, post("/api/admin/orders/" + id + "/approve", null,
                headers(null, null, ADMIN)).getStatusCode().value());
        assertEquals(409, post("/api/admin/orders/" + id + "/reject", null,
                headers(null, null, ADMIN)).getStatusCode().value());

        ResponseEntity<JsonNode> paid = post("/api/orders/" + id + "/simulate", null,
                headers(visitor, null, null));
        assertEquals(200, paid.getStatusCode().value(), String.valueOf(paid.getBody()));
        assertEquals("ISSUED", paid.getBody().get("state").asText());
        assertEquals("TT-" + id, paid.getBody().get("policy").asText());
        assertEquals(underwriting,
                paid.getBody().get("snapshot").get("underwriting").get("underwritingId").asText());
        assertEquals(409, post("/api/admin/orders/" + id + "/approve", null,
                headers(null, null, ADMIN)).getStatusCode().value());
    }

    @Test
    void manualReviewRejectClosesOrderAndRejectsIllegalTransitions() throws Exception {
        UUID visitor = UUID.randomUUID();
        String underwriting = RULES.manualReview(visitor.toString(), "harbor", 28, 1);
        ResponseEntity<JsonNode> response = submit(visitor, UUID.randomUUID(),
                quoteBody(underwriting), null);
        assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
        String id = response.getBody().get("id").asText();
        assertEquals("UNDERWRITING_REVIEW", response.getBody().get("state").asText());

        assertEquals(403, post("/api/admin/orders/" + id + "/reject", null,
                headers(null, null, null)).getStatusCode().value());
        ResponseEntity<JsonNode> rejected = post("/api/admin/orders/" + id + "/reject", null,
                headers(null, null, ADMIN));
        assertEquals(200, rejected.getStatusCode().value(), String.valueOf(rejected.getBody()));
        assertEquals("CLOSED", rejected.getBody().get("state").asText());
        assertEquals(underwriting,
                rejected.getBody().get("snapshot").get("underwriting").get("underwritingId").asText());
        assertEquals(409, post("/api/orders/" + id + "/simulate", null,
                headers(visitor, null, null)).getStatusCode().value());
        assertEquals(409, post("/api/admin/orders/" + id + "/reject", null,
                headers(null, null, ADMIN)).getStatusCode().value());
        assertEquals(409, post("/api/admin/orders/" + id + "/approve", null,
                headers(null, null, ADMIN)).getStatusCode().value());
        assertEquals(404, post("/api/admin/orders/" + UUID.randomUUID() + "/approve", null,
                headers(null, null, ADMIN)).getStatusCode().value());
        assertEquals(404, post("/api/admin/orders/" + UUID.randomUUID() + "/reject", null,
                headers(null, null, ADMIN)).getStatusCode().value());

        // 非待人工核保状态的普通投保单不允许审批或拒绝。
        UUID fastVisitor = UUID.randomUUID();
        String fastId = submit(fastVisitor, UUID.randomUUID(), quoteBody(null), null)
                .getBody().get("id").asText();
        waitForState(fastVisitor, fastId, "PENDING");
        assertEquals(409, post("/api/admin/orders/" + fastId + "/approve", null,
                headers(null, null, ADMIN)).getStatusCode().value());
        assertEquals(409, post("/api/admin/orders/" + fastId + "/reject", null,
                headers(null, null, ADMIN)).getStatusCode().value());
    }

    @Test
    void snapshotRemainsImmutableAfterRepriceAndDisableForPendingAndIssuedOrders() throws Exception {
        UUID visitor = UUID.randomUUID();
        Map<String, Object> body = quoteBody(null);
        String pendingId = submit(visitor, UUID.randomUUID(), body, null).getBody().get("id").asText();
        waitForState(visitor, pendingId, "PENDING");
        String issuedId = submit(visitor, UUID.randomUUID(), body, null).getBody().get("id").asText();
        waitForState(visitor, issuedId, "PENDING");
        ResponseEntity<JsonNode> paid = post("/api/orders/" + issuedId + "/simulate", null,
                headers(visitor, null, null));
        assertEquals(200, paid.getStatusCode().value(), String.valueOf(paid.getBody()));
        String policy = paid.getBody().get("policy").asText();
        JsonNode pendingBefore = orderById(visitor, pendingId);
        JsonNode issuedBefore = orderById(visitor, issuedId);
        JsonNode pendingSnapshot = pendingBefore.get("snapshot");
        JsonNode issuedSnapshot = issuedBefore.get("snapshot");
        assertEquals("PENDING", pendingBefore.get("state").asText());
        assertEquals("ISSUED", issuedBefore.get("state").asText());
        assertMoney("360.00", pendingSnapshot.get("premium"));
        assertMoney("0.0010", pendingSnapshot.get("plan").get("rate"));

        try {
            assertEquals(200, admin(HttpMethod.PUT, "/api/admin/plans/harbor-basic/rate",
                    Map.of("rate", new BigDecimal("0.0020"))).getStatusCode().value());
            ResponseEntity<JsonNode> requoted = post("/api/quote", body, headers(null, null, null));
            assertEquals(200, requoted.getStatusCode().value(), String.valueOf(requoted.getBody()));
            assertMoney("720.00", requoted.getBody().get("premium"));

            JsonNode pendingAfterRate = orderById(visitor, pendingId);
            JsonNode issuedAfterRate = orderById(visitor, issuedId);
            assertEquals(pendingSnapshot, pendingAfterRate.get("snapshot"));
            assertEquals(issuedSnapshot, issuedAfterRate.get("snapshot"));
            assertMoney("360.00", pendingAfterRate.get("premium"));
            assertMoney("360.00", issuedAfterRate.get("premium"));
            assertEquals("TT-" + issuedId, issuedAfterRate.get("policy").asText());
            assertEquals(policy, issuedAfterRate.get("policy").asText());

            assertEquals(200, admin(HttpMethod.PUT, "/api/admin/plans/harbor-basic/enabled",
                    Map.of("enabled", false)).getStatusCode().value());
            ResponseEntity<JsonNode> unavailable = post("/api/quote", body, headers(null, null, null));
            assertEquals(400, unavailable.getStatusCode().value(), String.valueOf(unavailable.getBody()));

            // 产品下架同样不影响已提交投保单与已出单保单。
            Map<String, Object> productOff = new LinkedHashMap<>();
            productOff.put("id", "harbor");
            productOff.put("name", "晴湾住院医疗险");
            productOff.put("kind", "HEALTH");
            productOff.put("rate", new BigDecimal("0.0010"));
            productOff.put("enabled", false);
            assertEquals(200, admin(HttpMethod.PUT, "/api/products", productOff).getStatusCode().value());
            ResponseEntity<JsonNode> productGone = post("/api/quote", body, headers(null, null, null));
            assertEquals(404, productGone.getStatusCode().value(), String.valueOf(productGone.getBody()));

            JsonNode pendingAfterDisable = orderById(visitor, pendingId);
            JsonNode issuedAfterDisable = orderById(visitor, issuedId);
            assertEquals("PENDING", pendingAfterDisable.get("state").asText());
            assertEquals(pendingSnapshot, pendingAfterDisable.get("snapshot"));
            assertEquals("ISSUED", issuedAfterDisable.get("state").asText());
            assertEquals(issuedSnapshot, issuedAfterDisable.get("snapshot"));

            ResponseEntity<JsonNode> paidLater = post("/api/orders/" + pendingId + "/simulate",
                    null, headers(visitor, null, null));
            assertEquals(200, paidLater.getStatusCode().value(), String.valueOf(paidLater.getBody()));
            assertEquals("ISSUED", paidLater.getBody().get("state").asText());
            assertEquals("TT-" + pendingId, paidLater.getBody().get("policy").asText());
            assertMoney("360.00", paidLater.getBody().get("premium"));
            assertEquals(pendingSnapshot, paidLater.getBody().get("snapshot"));
            assertEquals(issuedSnapshot, orderById(visitor, issuedId).get("snapshot"));
        } finally {
            Map<String, Object> productOn = new LinkedHashMap<>();
            productOn.put("id", "harbor");
            productOn.put("name", "晴湾住院医疗险");
            productOn.put("kind", "HEALTH");
            productOn.put("rate", new BigDecimal("0.0010"));
            productOn.put("enabled", true);
            admin(HttpMethod.PUT, "/api/products", productOn);
            admin(HttpMethod.PUT, "/api/admin/plans/harbor-basic/enabled", Map.of("enabled", true));
            admin(HttpMethod.PUT, "/api/admin/plans/harbor-basic/rate",
                    Map.of("rate", new BigDecimal("0.0010")));
        }
    }

    @Test
    void eightWayConcurrentSubmitReturnsSingleOrderOverHttp() throws Exception {
        UUID visitor = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        Map<String, Object> body = quoteBody(null);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return submit(visitor, key, body, null);
                }));
            }
            start.countDown();
            List<String> ids = new ArrayList<>();
            for (Future<ResponseEntity<JsonNode>> future : futures) {
                ResponseEntity<JsonNode> response = future.get(10, TimeUnit.SECONDS);
                assertEquals(202, response.getStatusCode().value(), String.valueOf(response.getBody()));
                ids.add(response.getBody().get("id").asText());
            }
            assertEquals(1, ids.stream().distinct().count(), ids.toString());
            String id = ids.get(0);
            assertEquals(1, get("/api/orders", headers(visitor, null, null)).getBody().size());
            assertEquals(id, get("/api/orders", headers(visitor, null, null))
                    .getBody().get(0).get("id").asText());

            Map<String, Object> changed = new LinkedHashMap<>(body);
            changed.put("age", 30);
            ResponseEntity<JsonNode> conflict = submit(visitor, key, changed, null);
            assertEquals(409, conflict.getStatusCode().value(), String.valueOf(conflict.getBody()));
            assertEquals(1, get("/api/orders", headers(visitor, null, null)).getBody().size());
        } finally {
            pool.shutdownNow();
        }
    }

    private void assertSubmitRejected(UUID visitor, Map<String, Object> body, int status, String fragment) {
        ResponseEntity<JsonNode> response = submit(visitor, UUID.randomUUID(), body, null);
        assertEquals(status, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        assertTrue(response.getBody().get("message").asText().contains(fragment),
                "expected message to contain [" + fragment + "] but was " + response.getBody());
    }

    private JsonNode orderById(UUID visitor, String id) {
        ResponseEntity<JsonNode> response = get("/api/orders", headers(visitor, null, null));
        assertEquals(200, response.getStatusCode().value());
        JsonNode order = findOrder(response.getBody(), id);
        assertNotNull(order, "order " + id + " not found in " + response.getBody());
        return order;
    }

    private static JsonNode findOrder(JsonNode orders, String id) {
        if (orders == null || !orders.isArray()) return null;
        for (JsonNode order : orders) {
            if (id.equals(order.path("id").asText())) return order;
        }
        return null;
    }

    private Map<String, Object> quoteBody(String underwritingId) {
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
        return body;
    }

    private ResponseEntity<JsonNode> submit(UUID visitor, UUID key, Map<String, Object> body, String admin) {
        return post("/api/orders", body, headers(visitor, key, admin));
    }

    private HttpHeaders headers(UUID visitor, UUID key, String admin) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (visitor != null) headers.set("X-Visitor", visitor.toString());
        if (key != null) headers.set("Idempotency-Key", key.toString());
        if (admin != null) headers.set("X-Admin", admin);
        return headers;
    }

    private ResponseEntity<JsonNode> post(String path, Object body, HttpHeaders headers) {
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(String path, HttpHeaders headers) {
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> admin(HttpMethod method, String path, Object body) {
        return http.exchange(path, method, new HttpEntity<>(body, headers(null, null, ADMIN)), JsonNode.class);
    }

    private JsonNode waitForState(UUID visitor, String id, String state) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            ResponseEntity<JsonNode> response = get("/api/orders", headers(visitor, null, null));
            assertEquals(200, response.getStatusCode().value());
            for (JsonNode order : response.getBody()) {
                if (id.equals(order.get("id").asText())) {
                    last = order;
                    if (state.equals(order.get("state").asText())) return order;
                }
            }
            Thread.sleep(50);
        }
        fail("order " + id + " did not reach " + state + ", last=" + last);
        return last;
    }

    private static void assertMoney(String expected, JsonNode actual) {
        assertNotNull(actual, "missing numeric value " + expected);
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()),
                "expected " + expected + " but was " + actual);
    }
}
