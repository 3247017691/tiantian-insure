package cn.tiantian.insurance;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

/** 通过真实 HTTP 行为验证产品聚合缓存命中与改价/新增方案后的事务联动淘汰。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.poll=3600000",
            "app.admin=test-admin-token",
            "spring.datasource.url=jdbc:h2:mem:cache;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        })
class CatalogCacheHttpTest {
    private static final String ADMIN = "test-admin-token";

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate db;

    @Test
    void cachesDetailAndListAndEvictsAfterAdminCommits() {
        // 先读取两次，填充并命中产品详情缓存与产品列表缓存。
        JsonNode firstDetail = detail("harbor");
        assertEquals(2, firstDetail.get("plans").size());
        assertMoney("0.0010", firstDetail.get("plans").get(0).get("rate"));
        JsonNode secondDetail = detail("harbor");
        assertMoney("0.0010", secondDetail.get("plans").get(0).get("rate"));
        JsonNode firstList = list();
        assertEquals(2, harborSummary(firstList).get("planCount").asInt());
        assertMoney("0.0010", harborSummary(firstList).get("rate"));

        // 绕过服务直接改库，若第二次读取仍返回旧值，说明缓存确实生效。
        db.update("UPDATE product_plan SET rate=? WHERE id=?", new BigDecimal("0.009900"), "harbor-basic");
        assertMoney("0.0010", detail("harbor").get("plans").get(0).get("rate"));
        assertMoney("0.0010", harborSummary(list()).get("rate"));

        // 运营改费率：事务提交后显式淘汰聚合缓存与列表缓存，下一次详情和试算立即生效。
        ResponseEntity<JsonNode> rateUpdated = admin(HttpMethod.PUT,
                "/api/admin/plans/harbor-basic/rate", Map.of("rate", new BigDecimal("0.0020")));
        assertEquals(200, rateUpdated.getStatusCode().value(), String.valueOf(rateUpdated.getBody()));
        assertMoney("0.0020", detail("harbor").get("plans").get(0).get("rate"));
        assertMoney("0.0020", harborSummary(list()).get("rate"));
        JsonNode requoted = quote(Map.of("product", "harbor", "planId", "harbor-basic",
                "age", 30, "amount", 300000));
        assertMoney("720.00", requoted.get("premium"));

        // 运营新增方案：详情缓存被淘汰，新方案立即出现。
        Map<String, Object> create = new LinkedHashMap<>();
        create.put("id", "harbor-cache-new");
        create.put("productId", "harbor");
        create.put("name", "缓存验证版");
        create.put("enabled", true);
        create.put("rate", new BigDecimal("0.0015"));
        create.put("waitDays", 20);
        create.put("deductible", new BigDecimal("300.00"));
        create.put("amountMin", 1000);
        create.put("amountMax", 200000);
        create.put("amountStep", 1000);
        create.put("ageMin", 18);
        create.put("ageMax", 60);
        create.put("occupationMax", 4);
        create.put("highRiskOccupation", 4);
        create.put("highRiskAmountCap", 100000);
        create.put("periodOptions", List.of(Map.of("coveragePeriod", 1, "paymentPeriod", 1)));
        create.put("coverages", List.of(Map.of("id", "harbor-cache-new-inpatient",
                "name", "住院医疗费用报销", "description", "住院医疗费用按约定比例报销",
                "benefitRatio", new BigDecimal("0.80"))));
        ResponseEntity<JsonNode> created = admin(HttpMethod.POST, "/api/admin/plans", create);
        assertEquals(200, created.getStatusCode().value(), String.valueOf(created.getBody()));
        JsonNode afterAdd = detail("harbor");
        assertEquals(3, afterAdd.get("plans").size());
        assertEquals("harbor-cache-new", afterAdd.get("plans").get(2).get("id").asText());
        assertMoney("0.0015", afterAdd.get("plans").get(2).get("rate"));
        assertEquals(3, harborSummary(list()).get("planCount").asInt());

        // 补齐新方案因子后立即试算；修改因子后下一次试算与详情同样立即反映新系数。
        factor("harbor-cache-new", "AGE_BAND", "18-60", "1.20");
        factor("harbor-cache-new", "GENDER", "MALE", "1.00");
        factor("harbor-cache-new", "OCCUPATION_CLASS", "1", "1.00");
        factor("harbor-cache-new", "SOCIAL_INSURANCE", "YES", "1.00");
        factor("harbor-cache-new", "COVERAGE_PERIOD", "1", "1.00");
        factor("harbor-cache-new", "PAYMENT_PERIOD", "1", "1.00");
        JsonNode newQuote = quote(cacheNewQuote());
        assertEquals("harbor-cache-new", newQuote.get("planId").asText());
        assertMoney("180.00", newQuote.get("premium"));

        ResponseEntity<JsonNode> factorUpdated = admin(HttpMethod.PUT,
                "/api/admin/plans/harbor-cache-new/factors/AGE_BAND/18-60",
                Map.of("multiplier", new BigDecimal("1.50")));
        assertEquals(200, factorUpdated.getStatusCode().value(), String.valueOf(factorUpdated.getBody()));
        JsonNode newDetailAgain = detail("harbor");
        assertEquals(3, newDetailAgain.get("plans").size());
        boolean factorRefreshed = false;
        for (JsonNode factor : newDetailAgain.get("plans").get(2).get("factors")) {
            if ("AGE_BAND".equals(factor.get("dimension").asText())
                    && "18-60".equals(factor.get("value").asText())) {
                factorRefreshed = true;
                assertMoney("1.5", factor.get("multiplier"));
            }
        }
        assertTrue(factorRefreshed);
        assertMoney("225.00", quote(cacheNewQuote()).get("premium"));

        // 下架方案后详情立即隐藏，试算返回 400。
        ResponseEntity<JsonNode> disabled = admin(HttpMethod.PUT,
                "/api/admin/plans/harbor-cache-new/enabled", Map.of("enabled", false));
        assertEquals(200, disabled.getStatusCode().value());
        assertEquals(2, detail("harbor").get("plans").size());
        ResponseEntity<JsonNode> disabledQuote = call(HttpMethod.POST, "/api/quote", cacheNewQuote(), null);
        assertEquals(400, disabledQuote.getStatusCode().value());
    }

    private Map<String, Object> cacheNewQuote() {
        Map<String, Object> quote = new LinkedHashMap<>();
        quote.put("product", "harbor");
        quote.put("planId", "harbor-cache-new");
        quote.put("age", 30);
        quote.put("gender", "MALE");
        quote.put("occupationClass", 1);
        quote.put("socialInsurance", true);
        quote.put("coveragePeriod", 1);
        quote.put("paymentPeriod", 1);
        quote.put("amount", 100000);
        return quote;
    }

    private void factor(String planId, String dimension, String value, String multiplier) {
        ResponseEntity<JsonNode> response = admin(HttpMethod.PUT,
                "/api/admin/plans/" + planId + "/factors",
                Map.of("dimension", dimension, "value", value,
                        "multiplier", new BigDecimal(multiplier)));
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
    }

    private JsonNode detail(String id) {
        ResponseEntity<JsonNode> response = call(HttpMethod.GET, "/api/products/" + id, null, null);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        return response.getBody();
    }

    private JsonNode list() {
        ResponseEntity<JsonNode> response = call(HttpMethod.GET, "/api/products", null, null);
        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        return response.getBody();
    }

    private JsonNode harborSummary(JsonNode list) {
        for (JsonNode product : list) {
            if ("harbor".equals(product.get("id").asText())) return product;
        }
        fail("harbor not found in product list");
        return null;
    }

    private JsonNode quote(Map<String, Object> body) {
        ResponseEntity<JsonNode> response = call(HttpMethod.POST, "/api/quote", body, null);
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        return response.getBody();
    }

    private ResponseEntity<JsonNode> admin(HttpMethod method, String path, Object body) {
        return call(method, path, body, ADMIN);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, Object body, String adminToken) {
        HttpHeaders headers = new HttpHeaders();
        if (adminToken != null) headers.set("X-Admin", adminToken);
        if (body != null) headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private void assertMoney(String expected, JsonNode actual) {
        assertNotNull(actual);
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()),
                "expected " + expected + " but was " + actual);
    }
}
