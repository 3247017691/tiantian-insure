package cn.tiantian.insurance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

/** 通过真实 HTTP 接口验证运营管理鉴权、配置校验与方案/费率/因子修改。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.poll=3600000",
            "app.admin=test-admin-token",
            "spring.datasource.url=jdbc:h2:mem:admin;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        })
class AdminCatalogHttpTest {
    private static final String ADMIN = "test-admin-token";

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;

    @Test
    void adminEndpointsRejectMissingOrWrongTokenWith403() {
        Map<String, Object> rate = Map.of("rate", new BigDecimal("0.0020"));
        assertEquals(403, call(HttpMethod.PUT, "/api/admin/plans/harbor-basic/rate", rate, null)
                .getStatusCode().value());
        assertEquals(403, call(HttpMethod.PUT, "/api/admin/plans/harbor-basic/rate", rate, "wrong-token")
                .getStatusCode().value());
        assertEquals(403, call(HttpMethod.PUT, "/api/admin/plans/harbor-basic/enabled",
                Map.of("enabled", false), null).getStatusCode().value());
        assertEquals(403, call(HttpMethod.PUT, "/api/admin/plans/harbor-basic/factors",
                Map.of("dimension", "GENDER", "value", "MALE", "multiplier", 1.1), "wrong").getStatusCode().value());
        assertEquals(403, call(HttpMethod.POST, "/api/admin/plans", Map.of("id", "x-plan"), null)
                .getStatusCode().value());
        assertEquals(403, call(HttpMethod.PUT, "/api/products",
                Map.of("id", "harbor", "name", "晴湾住院医疗险", "kind", "HEALTH",
                        "rate", new BigDecimal("0.0010"), "enabled", true), "wrong-token")
                .getStatusCode().value());
        // 未授权请求不产生任何修改。
        JsonNode harbor = get("/api/products/harbor").getBody();
        assertNotNull(harbor);
        assertEquals(0, new BigDecimal("0.0010").compareTo(
                harbor.get("plans").get(0).get("rate").decimalValue()));
    }

    @Test
    void adminAddsPlanModifiesRateFactorAndEnabledState() {
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("id", "harbor-promo");
        create.put("productId", "harbor");
        create.put("name", "推广版");
        create.put("enabled", true);
        create.put("rate", new BigDecimal("0.0016"));
        create.put("waitDays", 15);
        create.put("deductible", new BigDecimal("500.00"));
        create.put("amountMin", 1000);
        create.put("amountMax", 300000);
        create.put("amountStep", 1000);
        create.put("ageMin", 18);
        create.put("ageMax", 60);
        create.put("occupationMax", 4);
        create.put("highRiskOccupation", 4);
        create.put("highRiskAmountCap", 150000);
        create.put("periodOptions", List.of(Map.of("coveragePeriod", 1, "paymentPeriod", 1)));
        create.put("coverages", List.of(
                Map.of("id", "harbor-promo-inpatient", "name", "住院医疗费用报销",
                        "description", "住院医疗费用按约定比例报销", "benefitRatio", new BigDecimal("0.80")),
                Map.of("id", "harbor-promo-outpatient", "name", "门诊手术费用报销",
                        "description", "门诊手术费用按约定比例报销", "benefitRatio", new BigDecimal("0.60"))));

        ResponseEntity<JsonNode> created = call(HttpMethod.POST, "/api/admin/plans", create, ADMIN);
        assertEquals(200, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode createdPlan = created.getBody();
        assertNotNull(createdPlan);
        assertEquals("harbor-promo", createdPlan.get("id").asText());
        assertEquals("推广版", createdPlan.get("name").asText());
        assertTrue(createdPlan.get("enabled").asBoolean());
        assertEquals(2, createdPlan.get("coverages").size());
        assertEquals(1, createdPlan.get("periodOptions").size());

        JsonNode harbor = get("/api/products/harbor").getBody();
        assertNotNull(harbor);
        assertEquals(3, harbor.get("plans").size());
        assertEquals("harbor-promo", harbor.get("plans").get(2).get("id").asText());

        // 新方案需要补齐试算因子后才能试算。
        upsertFactor("harbor-promo", "AGE_BAND", "18-60", "1.20");
        upsertFactor("harbor-promo", "GENDER", "MALE", "1.00");
        upsertFactor("harbor-promo", "OCCUPATION_CLASS", "1", "1.00");
        upsertFactor("harbor-promo", "SOCIAL_INSURANCE", "YES", "1.00");
        upsertFactor("harbor-promo", "COVERAGE_PERIOD", "1", "1.00");
        upsertFactor("harbor-promo", "PAYMENT_PERIOD", "1", "1.00");

        JsonNode firstQuote = quotePromo();
        assertEquals("PROTECTION", firstQuote.get("strategy").asText());
        assertEquals("harbor-promo", firstQuote.get("planId").asText());
        assertMoney("192.00", firstQuote.get("premium"));
        assertMoney("1.2", firstQuote.get("totalFactor"));
        assertMoney("80000.00", firstQuote.get("coverages").get(0).get("benefitAmount"));

        ResponseEntity<JsonNode> rateUpdated = call(HttpMethod.PUT,
                "/api/admin/plans/harbor-promo/rate", Map.of("rate", new BigDecimal("0.0020")), ADMIN);
        assertEquals(200, rateUpdated.getStatusCode().value(), String.valueOf(rateUpdated.getBody()));
        assertNotNull(rateUpdated.getBody());
        assertMoney("0.0020", rateUpdated.getBody().get("rate"));
        assertMoney("240.00", quotePromo().get("premium"));

        ResponseEntity<JsonNode> factorUpdated = call(HttpMethod.PUT,
                "/api/admin/plans/harbor-promo/factors/AGE_BAND/18-60",
                Map.of("multiplier", new BigDecimal("1.50")), ADMIN);
        assertEquals(200, factorUpdated.getStatusCode().value(), String.valueOf(factorUpdated.getBody()));
        assertMoney("300.00", quotePromo().get("premium"));

        // 也可以通过请求体维度字段更新同一因子。
        ResponseEntity<JsonNode> factorBody = call(HttpMethod.PUT,
                "/api/admin/plans/harbor-promo/factors",
                Map.of("dimension", "AGE_BAND", "value", "18-60", "multiplier", new BigDecimal("1.20")), ADMIN);
        assertEquals(200, factorBody.getStatusCode().value(), String.valueOf(factorBody.getBody()));
        assertMoney("240.00", quotePromo().get("premium"));

        ResponseEntity<JsonNode> disabled = call(HttpMethod.PUT,
                "/api/admin/plans/harbor-promo/enabled", Map.of("enabled", false), ADMIN);
        assertEquals(200, disabled.getStatusCode().value(), String.valueOf(disabled.getBody()));
        assertFalse(disabled.getBody().get("enabled").asBoolean());
        JsonNode afterDisable = get("/api/products/harbor").getBody();
        assertNotNull(afterDisable);
        assertEquals(2, afterDisable.get("plans").size());
        ResponseEntity<JsonNode> disabledQuote = call(HttpMethod.POST, "/api/quote",
                promoQuoteBody(), null);
        assertEquals(400, disabledQuote.getStatusCode().value());
        assertTrue(disabledQuote.getBody().path("message").asText("").contains("停用"),
                String.valueOf(disabledQuote.getBody()));

        ResponseEntity<JsonNode> reenabled = call(HttpMethod.PUT,
                "/api/admin/plans/harbor-promo/enabled", Map.of("enabled", true), ADMIN);
        assertEquals(200, reenabled.getStatusCode().value());
        assertEquals(3, get("/api/products/harbor").getBody().get("plans").size());
    }

    @Test
    void adminUpsertsPlanWithPutAndMergesPartialFields() {
        Map<String, Object> create = validNewPlan("breeze-upsert");
        create.put("productId", "breeze");
        create.put("coverages", List.of(Map.of("id", "breeze-upsert-basic", "name", "基础责任",
                "description", "基础保障责任", "benefitRatio", new BigDecimal("1.00"))));
        ResponseEntity<JsonNode> created = call(HttpMethod.PUT,
                "/api/admin/plans/breeze-upsert", create, ADMIN);
        assertEquals(200, created.getStatusCode().value(), String.valueOf(created.getBody()));
        assertMoney("0.001", created.getBody().get("rate"));

        ResponseEntity<JsonNode> merged = call(HttpMethod.PUT,
                "/api/admin/plans/breeze-upsert",
                Map.of("name", "更新后的方案名", "rate", new BigDecimal("0.0015")), ADMIN);
        assertEquals(200, merged.getStatusCode().value(), String.valueOf(merged.getBody()));
        JsonNode plan = merged.getBody();
        assertNotNull(plan);
        assertEquals("更新后的方案名", plan.get("name").asText());
        assertMoney("0.0015", plan.get("rate"));
        assertEquals("breeze", plan.get("productId").asText());
        assertEquals(1, plan.get("periodOptions").size());
        assertEquals(1, plan.get("coverages").size());
        assertTrue(plan.get("enabled").asBoolean());
        assertEquals(400, call(HttpMethod.PUT, "/api/admin/plans/breeze-upsert",
                Map.of("id", "mismatched-id", "name", "x"), ADMIN).getStatusCode().value());
    }

    @Test
    void adminRejectsInvalidConfigurationWith400() {
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/rate",
                Map.of("rate", new BigDecimal("-0.001")), "费率");
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/rate",
                Map.of("rate", BigDecimal.ZERO), "费率");
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/rate",
                Map.of(), "费率");
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/factors",
                Map.of("dimension", "UNKNOWN", "value", "X", "multiplier", 1.1), "维度");
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/factors",
                Map.of("dimension", "GENDER", "value", "OTHER", "multiplier", 1.1), "性别");
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/factors",
                Map.of("dimension", "GENDER", "value", "MALE", "multiplier", -1), "乘数");
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/factors",
                Map.of("dimension", "AGE_BAND", "value", "30-20", "multiplier", 1.1), "年龄段");
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/factors",
                Map.of("dimension", "OCCUPATION_CLASS", "value", "9", "multiplier", 1.1), "职业等级");
        assertBadRequest(HttpMethod.PUT, "/api/admin/plans/peak-basic/enabled",
                Map.of(), "启用");

        Map<String, Object> badId = new LinkedHashMap<>();
        badId.put("id", "Bad_ID");
        badId.put("productId", "harbor");
        badId.put("name", "非法标识");
        badId.put("rate", new BigDecimal("0.001"));
        assertBadRequest(HttpMethod.POST, "/api/admin/plans", badId, "标识");

        Map<String, Object> invalid = validNewPlan("harbor-invalid");
        invalid.put("amountMax", 500);
        invalid.put("amountMin", 1000);
        assertBadRequest(HttpMethod.POST, "/api/admin/plans", invalid, "金额");
        invalid = validNewPlan("harbor-invalid");
        invalid.put("ageMin", 70);
        invalid.put("ageMax", 60);
        assertBadRequest(HttpMethod.POST, "/api/admin/plans", invalid, "年龄");
        invalid = validNewPlan("harbor-invalid");
        invalid.put("periodOptions", List.of());
        assertBadRequest(HttpMethod.POST, "/api/admin/plans", invalid, "期间");
        invalid = validNewPlan("harbor-invalid");
        invalid.put("coverages", List.of());
        assertBadRequest(HttpMethod.POST, "/api/admin/plans", invalid, "责任");
        invalid = validNewPlan("harbor-invalid");
        invalid.put("productId", "missing-product");
        assertBadRequest(HttpMethod.POST, "/api/admin/plans", invalid, "产品");
        invalid = validNewPlan("harbor-invalid");
        invalid.put("rate", new BigDecimal("-0.01"));
        assertBadRequest(HttpMethod.POST, "/api/admin/plans", invalid, "费率");
        invalid = validNewPlan("harbor-basic");
        assertBadRequest(HttpMethod.POST, "/api/admin/plans", invalid, "已存在");

        assertEquals(404, call(HttpMethod.PUT, "/api/admin/plans/missing-plan/rate",
                Map.of("rate", new BigDecimal("0.001")), ADMIN).getStatusCode().value());
    }

    @Test
    void legacyProductUpdateStillWorksForAdminAndUpdatesDefaultPlanRate() {
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("id", "legacy-demo");
        legacy.put("name", "遗留演示医疗险");
        legacy.put("kind", "HEALTH");
        legacy.put("rate", new BigDecimal("0.0010"));
        legacy.put("enabled", true);
        ResponseEntity<String> created = callRaw(HttpMethod.PUT, "/api/products", legacy, ADMIN);
        assertEquals(200, created.getStatusCode().value(), created.getBody());

        JsonNode detail = get("/api/products/legacy-demo").getBody();
        assertNotNull(detail);
        assertEquals(1, detail.get("plans").size());
        JsonNode plan = detail.get("plans").get(0);
        assertEquals("legacy-demo-default", plan.get("id").asText());
        assertMoney("0.0010", plan.get("rate"));
        assertEquals(11, plan.get("factors").size());

        JsonNode quote = quoteLegacy("legacy-demo", 30, 100000);
        assertMoney("100.00", quote.get("premium"));

        legacy.put("rate", new BigDecimal("0.0020"));
        assertEquals(200, callRaw(HttpMethod.PUT, "/api/products", legacy, ADMIN).getStatusCode().value());
        assertMoney("200.00", quoteLegacy("legacy-demo", 30, 100000).get("premium"));
        assertMoney("0.0020", get("/api/products/legacy-demo").getBody()
                .get("plans").get(0).get("rate"));

        // 与方案费率共用同一校验与精度：允许 >0.1 且不超过 1，并保留 6 位小数。
        legacy.put("rate", new BigDecimal("0.75"));
        assertEquals(200, callRaw(HttpMethod.PUT, "/api/products", legacy, ADMIN).getStatusCode().value());
        assertMoney("0.750000", get("/api/products/legacy-demo").getBody()
                .get("plans").get(0).get("rate"));
        legacy.put("rate", new BigDecimal("1.000000"));
        assertEquals(200, callRaw(HttpMethod.PUT, "/api/products", legacy, ADMIN).getStatusCode().value());
        legacy.put("rate", new BigDecimal("1.000001"));
        assertBadRequest(HttpMethod.PUT, "/api/products", legacy, "不超过 1");
        legacy.put("rate", new BigDecimal("0.0000001"));
        assertBadRequest(HttpMethod.PUT, "/api/products", legacy, "6 位小数");
        legacy.put("rate", new BigDecimal("0"));
        assertBadRequest(HttpMethod.PUT, "/api/products", legacy, "大于 0");
    }

    @Test
    void legacyProductUpdateWritesRateToFirstSortedPlan() {
        JsonNode before = get("/api/products/grove").getBody();
        assertNotNull(before);
        assertEquals(2, before.get("plans").size());
        String firstId = before.get("plans").get(0).get("id").asText();
        String secondId = before.get("plans").get(1).get("id").asText();
        BigDecimal secondRate = before.get("plans").get(1).get("rate").decimalValue();

        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("id", "grove");
        legacy.put("name", "青林定期寿险");
        legacy.put("kind", "LIFE");
        legacy.put("rate", new BigDecimal("0.5"));
        legacy.put("enabled", true);
        ResponseEntity<String> updated = callRaw(HttpMethod.PUT, "/api/products", legacy, ADMIN);
        assertEquals(200, updated.getStatusCode().value(), updated.getBody());

        JsonNode after = get("/api/products/grove").getBody();
        assertNotNull(after);
        assertEquals(2, after.get("plans").size());
        assertEquals(firstId, after.get("plans").get(0).get("id").asText());
        assertEquals(secondId, after.get("plans").get(1).get("id").asText());
        assertMoney("0.5", after.get("plans").get(0).get("rate"));
        assertEquals(0, secondRate.compareTo(
                after.get("plans").get(1).get("rate").decimalValue()),
                "legacy PUT must only update the first sorted plan");
    }

    private Map<String, Object> validNewPlan(String id) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id);
        body.put("productId", "harbor");
        body.put("name", "测试方案");
        body.put("enabled", true);
        body.put("rate", new BigDecimal("0.001"));
        body.put("waitDays", 30);
        body.put("deductible", new BigDecimal("0"));
        body.put("amountMin", 1000);
        body.put("amountMax", 100000);
        body.put("amountStep", 1000);
        body.put("ageMin", 18);
        body.put("ageMax", 60);
        body.put("occupationMax", 4);
        body.put("periodOptions", List.of(Map.of("coveragePeriod", 1, "paymentPeriod", 1)));
        body.put("coverages", List.of(Map.of("id", id + "-basic", "name", "基础责任",
                "description", "基础保障责任", "benefitRatio", new BigDecimal("1.00"))));
        return body;
    }

    private void upsertFactor(String planId, String dimension, String value, String multiplier) {
        ResponseEntity<JsonNode> response = call(HttpMethod.PUT,
                "/api/admin/plans/" + planId + "/factors",
                Map.of("dimension", dimension, "value", value, "multiplier", new BigDecimal(multiplier)), ADMIN);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
    }

    private Map<String, Object> promoQuoteBody() {
        Map<String, Object> quote = new LinkedHashMap<>();
        quote.put("product", "harbor");
        quote.put("planId", "harbor-promo");
        quote.put("age", 30);
        quote.put("gender", "MALE");
        quote.put("occupationClass", 1);
        quote.put("socialInsurance", true);
        quote.put("coveragePeriod", 1);
        quote.put("paymentPeriod", 1);
        quote.put("amount", 100000);
        return quote;
    }

    private JsonNode quotePromo() {
        ResponseEntity<JsonNode> response = call(HttpMethod.POST, "/api/quote", promoQuoteBody(), null);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        return response.getBody();
    }

    private JsonNode quoteLegacy(String product, int age, int amount) {
        ResponseEntity<JsonNode> response = call(HttpMethod.POST, "/api/quote",
                Map.of("product", product, "age", age, "amount", amount), null);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        return response.getBody();
    }

    private void assertBadRequest(HttpMethod method, String path, Map<String, Object> body,
                                  String reasonFragment) {
        ResponseEntity<JsonNode> response = call(method, path, body, ADMIN);
        assertEquals(400, response.getStatusCode().value(), path + " -> " + response.getBody());
        assertNotNull(response.getBody());
        String message = response.getBody().path("message").asText("");
        assertTrue(message.contains(reasonFragment),
                "message should contain [" + reasonFragment + "] but was [" + message + "]");
    }

    private ResponseEntity<JsonNode> get(String path) {
        return http.exchange(path, HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), JsonNode.class);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, Object body, String adminToken) {
        HttpHeaders headers = new HttpHeaders();
        if (adminToken != null) headers.set("X-Admin", adminToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<String> callRaw(HttpMethod method, String path, Object body, String adminToken) {
        HttpHeaders headers = new HttpHeaders();
        if (adminToken != null) headers.set("X-Admin", adminToken);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private void assertMoney(String expected, JsonNode actual) {
        assertNotNull(actual);
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()),
                "expected " + expected + " but was " + actual);
    }
}
