package cn.tiantian.insurance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

/** 通过保险服务真实 HTTP 接口验证产品目录与四步试算的外部行为。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.poll=3600000",
            "app.admin=test-admin-token",
            "spring.datasource.url=jdbc:h2:mem:catalog;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        })
class CatalogPricingHttpTest {
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;

    @Test
    void listsSixSeededProductsAcrossAllKinds() {
        ResponseEntity<JsonNode> response = get("/api/products", new HttpHeaders());
        assertEquals(200, response.getStatusCode().value());
        JsonNode list = response.getBody();
        assertNotNull(list);
        assertEquals(6, list.size());

        Map<String, JsonNode> byId = new HashMap<>();
        for (JsonNode item : list) {
            byId.put(item.get("id").asText(), item);
            assertTrue(item.get("enabled").asBoolean());
            assertTrue(item.get("planCount").asInt() >= 2);
        }
        assertEquals("HEALTH", byId.get("harbor").get("kind").asText());
        assertEquals("PROTECTION", byId.get("harbor").get("category").asText());
        assertEquals("CRITICAL_ILLNESS", byId.get("peak").get("kind").asText());
        assertEquals("LIFE", byId.get("grove").get("kind").asText());
        assertEquals("ACCIDENT", byId.get("breeze").get("kind").asText());
        assertEquals("ANNUITY", byId.get("tide").get("kind").asText());
        assertEquals("SAVINGS", byId.get("tide").get("category").asText());
        assertEquals("PENSION", byId.get("pine").get("kind").asText());
        assertEquals("SAVINGS", byId.get("pine").get("category").asText());
        assertMoney("0.0010", byId.get("harbor").get("rate"));
    }

    @Test
    void productDetailExposesPlansCoveragesFactorOptionsAndPeriodCombinations() {
        ResponseEntity<JsonNode> response = get("/api/products/harbor", new HttpHeaders());
        assertEquals(200, response.getStatusCode().value());
        JsonNode product = response.getBody();
        assertNotNull(product);
        assertEquals("harbor", product.get("id").asText());
        assertEquals("晴湾住院医疗险", product.get("name").asText());
        assertEquals("HEALTH", product.get("kind").asText());
        assertEquals("PROTECTION", product.get("category").asText());
        assertEquals("harbor", product.get("underwritingPack").asText());

        JsonNode plans = product.get("plans");
        assertEquals(2, plans.size());
        JsonNode basic = plans.get(0);
        assertEquals("harbor-basic", basic.get("id").asText());
        assertEquals("基础版", basic.get("name").asText());
        assertMoney("0.0010", basic.get("rate"));
        assertEquals(30, basic.get("waitDays").asInt());
        assertMoney("1000", basic.get("deductible"));
        assertEquals(1000, basic.get("amountMin").asInt());
        assertEquals(500000, basic.get("amountMax").asInt());
        assertEquals(1000, basic.get("amountStep").asInt());
        assertEquals(18, basic.get("ageMin").asInt());
        assertEquals(60, basic.get("ageMax").asInt());
        assertEquals(3, basic.get("occupationMax").asInt());
        assertEquals(3, basic.get("highRiskOccupation").asInt());
        assertEquals(200000, basic.get("highRiskAmountCap").asInt());
        assertEquals(1, basic.get("periodOptions").size());
        assertEquals(1, basic.get("periodOptions").get(0).get("coveragePeriod").asInt());
        assertEquals(1, basic.get("periodOptions").get(0).get("paymentPeriod").asInt());

        JsonNode coverages = basic.get("coverages");
        assertEquals(2, coverages.size());
        assertEquals("住院医疗费用报销", coverages.get(0).get("name").asText());
        assertMoney("0.8", coverages.get(0).get("benefitRatio"));

        Map<String, Integer> factorCounts = new HashMap<>();
        boolean ageBandPresent = false;
        for (JsonNode factor : basic.get("factors")) {
            factorCounts.merge(factor.get("dimension").asText(), 1, Integer::sum);
            assertFalse(factor.get("label").asText().isBlank());
            assertTrue(factor.get("multiplier").decimalValue().signum() > 0);
            if ("AGE_BAND".equals(factor.get("dimension").asText())
                    && "31-35".equals(factor.get("value").asText())) {
                ageBandPresent = true;
                assertMoney("1.8", factor.get("multiplier"));
            }
        }
        assertEquals(8, factorCounts.get("AGE_BAND"));
        assertEquals(2, factorCounts.get("GENDER"));
        assertEquals(4, factorCounts.get("OCCUPATION_CLASS"));
        assertEquals(2, factorCounts.get("SOCIAL_INSURANCE"));
        assertEquals(1, factorCounts.get("COVERAGE_PERIOD"));
        assertEquals(1, factorCounts.get("PAYMENT_PERIOD"));
        assertTrue(ageBandPresent);

        JsonNode pine = get("/api/products/pine", new HttpHeaders()).getBody();
        assertNotNull(pine);
        JsonNode pinePlus = pine.get("plans").get(1);
        assertEquals("pine-plus", pinePlus.get("id").asText());
        assertEquals(2, pinePlus.get("periodOptions").size());
        assertEquals(20, pinePlus.get("periodOptions").get(0).get("coveragePeriod").asInt());
        assertEquals(10, pinePlus.get("periodOptions").get(0).get("paymentPeriod").asInt());
        assertEquals(20, pinePlus.get("periodOptions").get(1).get("paymentPeriod").asInt());

        assertEquals(404, get("/api/products/not-a-product", new HttpHeaders()).getStatusCode().value());
    }

    @Test
    void protectionQuoteRunsFourStepsAndKeepsLegacyFields() {
        Map<String, Object> request = new java.util.LinkedHashMap<>();
        request.put("product", "harbor");
        request.put("planId", "harbor-basic");
        request.put("age", 28);
        request.put("gender", "FEMALE");
        request.put("occupationClass", 2);
        request.put("socialInsurance", false);
        request.put("coveragePeriod", 1);
        request.put("paymentPeriod", 1);
        request.put("amount", 300000);
        ResponseEntity<JsonNode> response = send(HttpMethod.POST, "/api/quote", request, new HttpHeaders());
        assertEquals(200, response.getStatusCode().value(), String.valueOf(response.getBody()));
        JsonNode quote = response.getBody();
        assertNotNull(quote);
        assertEquals("晴湾住院医疗险", quote.get("name").asText());
        assertEquals("harbor", quote.get("productId").asText());
        assertEquals("harbor-basic", quote.get("planId").asText());
        assertEquals("基础版", quote.get("planName").asText());
        assertEquals("HEALTH", quote.get("kind").asText());
        assertEquals("PROTECTION", quote.get("strategy").asText());
        assertMoney("470.25", quote.get("premium"));
        assertTrue(quote.get("maturity").isNull());
        assertMoney("0.0010", quote.get("rate"));
        assertEquals(30, quote.get("waitDays").asInt());
        assertMoney("1000", quote.get("deductible"));
        assertMoney("1.5675", quote.get("totalFactor"));
        assertTrue(quote.get("benefitSchedule").isArray());
        assertEquals(0, quote.get("benefitSchedule").size());

        JsonNode params = quote.get("params");
        assertEquals("harbor-basic", params.get("planId").asText());
        assertEquals(28, params.get("age").asInt());
        assertEquals("FEMALE", params.get("gender").asText());
        assertEquals(2, params.get("occupationClass").asInt());
        assertFalse(params.get("socialInsurance").asBoolean());
        assertEquals(1, params.get("coveragePeriod").asInt());
        assertEquals(1, params.get("paymentPeriod").asInt());
        assertEquals(300000, params.get("amount").asInt());

        JsonNode factors = quote.get("factors");
        assertEquals(6, factors.size());
        Map<String, JsonNode> byDimension = new HashMap<>();
        for (JsonNode factor : factors) byDimension.put(factor.get("dimension").asText(), factor);
        assertEquals("26-30", byDimension.get("AGE_BAND").get("value").asText());
        assertMoney("1.2", byDimension.get("AGE_BAND").get("multiplier"));
        assertMoney("0.95", byDimension.get("GENDER").get("multiplier"));
        assertMoney("1.10", byDimension.get("OCCUPATION_CLASS").get("multiplier"));
        assertMoney("1.25", byDimension.get("SOCIAL_INSURANCE").get("multiplier"));
        assertMoney("1.00", byDimension.get("COVERAGE_PERIOD").get("multiplier"));
        assertMoney("1.00", byDimension.get("PAYMENT_PERIOD").get("multiplier"));
        assertFalse(byDimension.get("AGE_BAND").get("displayValue").asText().isBlank());

        JsonNode coverages = quote.get("coverages");
        assertEquals(2, coverages.size());
        assertEquals("住院医疗费用报销", coverages.get(0).get("name").asText());
        assertMoney("240000", coverages.get(0).get("benefitAmount"));
        assertMoney("180000", coverages.get(1).get("benefitAmount"));
        assertEquals(30, coverages.get(0).get("waitDays").asInt());
        assertMoney("1000", coverages.get(0).get("deductible"));

        // 旧版三字段请求仍可按默认方案与默认因子完成试算，并保留 540/360 历史值。
        JsonNode legacy = send(HttpMethod.POST, "/api/quote",
                Map.of("product", "harbor", "age", 31, "amount", 300000), new HttpHeaders()).getBody();
        assertNotNull(legacy);
        assertMoney("540.00", legacy.get("premium"));
        assertEquals("harbor-basic", legacy.get("planId").asText());
        assertEquals("MALE", legacy.get("params").get("gender").asText());
        assertEquals(1, legacy.get("params").get("occupationClass").asInt());
        assertTrue(legacy.get("params").get("socialInsurance").asBoolean());
        assertMoney("1.8", legacy.get("totalFactor"));
        JsonNode age30 = send(HttpMethod.POST, "/api/quote",
                Map.of("product", "harbor", "age", 30, "amount", 300000), new HttpHeaders()).getBody();
        assertNotNull(age30);
        assertMoney("360.00", age30.get("premium"));
    }

    @Test
    void protectionQuotesAcrossKindsMatchWorkedExamples() {
        Map<String, Object> peak = new java.util.LinkedHashMap<>();
        peak.put("product", "peak");
        peak.put("planId", "peak-basic");
        peak.put("age", 40);
        peak.put("gender", "MALE");
        peak.put("occupationClass", 2);
        peak.put("socialInsurance", true);
        peak.put("coveragePeriod", 20);
        peak.put("paymentPeriod", 20);
        peak.put("amount", 300000);
        JsonNode peakQuote = send(HttpMethod.POST, "/api/quote", peak, new HttpHeaders()).getBody();
        assertNotNull(peakQuote);
        assertEquals("PROTECTION", peakQuote.get("strategy").asText());
        assertEquals("CRITICAL_ILLNESS", peakQuote.get("kind").asText());
        assertMoney("1454.52", peakQuote.get("premium"));
        assertMoney("2.4242", peakQuote.get("totalFactor"));
        assertMoney("300000", peakQuote.get("coverages").get(0).get("benefitAmount"));
        assertMoney("90000", peakQuote.get("coverages").get(1).get("benefitAmount"));

        Map<String, Object> grove = new java.util.LinkedHashMap<>();
        grove.put("product", "grove");
        grove.put("planId", "grove-basic");
        grove.put("age", 35);
        grove.put("gender", "MALE");
        grove.put("occupationClass", 1);
        grove.put("socialInsurance", true);
        grove.put("coveragePeriod", 30);
        grove.put("paymentPeriod", 30);
        grove.put("amount", 500000);
        JsonNode groveQuote = send(HttpMethod.POST, "/api/quote", grove, new HttpHeaders()).getBody();
        assertNotNull(groveQuote);
        assertEquals("LIFE", groveQuote.get("kind").asText());
        assertMoney("720.00", groveQuote.get("premium"));
        assertMoney("1.8", groveQuote.get("totalFactor"));

        JsonNode breezeQuote = send(HttpMethod.POST, "/api/quote",
                Map.of("product", "breeze", "planId", "breeze-basic", "age", 28,
                        "occupationClass", 2, "amount", 200000), new HttpHeaders()).getBody();
        assertNotNull(breezeQuote);
        assertEquals("ACCIDENT", breezeQuote.get("kind").asText());
        assertMoney("129.60", breezeQuote.get("premium"));
        assertMoney("1.08", breezeQuote.get("totalFactor"));
    }

    @Test
    void protectionQuoteRejectsInvalidParametersWithClearReasons() {
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 17, "amount", 300000),
                "年龄");
        assertBadRequest(Map.of("product", "peak", "planId", "peak-basic", "age", 56, "amount", 100000),
                "年龄");
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 30, "amount", 300500),
                "整数倍");
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 30, "amount", 600000),
                "500000");
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 30, "amount", 500),
                "1000");
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 30,
                "occupationClass", 4, "amount", 100000), "职业等级");
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 30,
                "occupationClass", 3, "amount", 300000), "高危职业");
        assertBadRequest(Map.of("product", "peak", "planId", "peak-basic", "age", 30,
                "coveragePeriod", 10, "paymentPeriod", 30, "amount", 100000), "期间");
        assertBadRequest(Map.of("product", "harbor", "planId", "grove-basic", "age", 30, "amount", 100000),
                "保障方案");
        assertBadRequest(Map.of("product", "harbor", "planId", "no-such-plan", "age", 30, "amount", 100000),
                "保障方案");
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 30,
                "gender", "OTHER", "amount", 100000), "性别");
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 30,
                "occupationClass", 5, "amount", 100000), "职业等级");
        assertBadRequest(Map.of("product", "harbor", "planId", "harbor-basic", "age", 30,
                "coveragePeriod", 1, "amount", 100000), "期间");
        ResponseEntity<JsonNode> missing = send(HttpMethod.POST, "/api/quote",
                Map.of("product", "not-a-product", "age", 30, "amount", 100000), new HttpHeaders());
        assertEquals(404, missing.getStatusCode().value());
    }

    @Test
    void savingsQuoteBuildsYearlyBenefitScheduleFromCompoundedCashValue() {
        JsonNode standard = send(HttpMethod.POST, "/api/quote",
                Map.of("product", "tide", "planId", "tide-standard", "age", 26, "amount", 10000),
                new HttpHeaders()).getBody();
        assertNotNull(standard);
        assertEquals("SAVINGS", standard.get("strategy").asText());
        assertEquals("ANNUITY", standard.get("kind").asText());
        assertEquals("tide-standard", standard.get("planId").asText());
        assertEquals("潮汐五年储蓄险", standard.get("name").asText());
        assertMoney("0.018", standard.get("rate"));
        assertMoney("10000.00", standard.get("premium"));
        assertMoney("52765.68", standard.get("maturity"));
        assertMoney("1.0", standard.get("totalFactor"));
        JsonNode schedule = standard.get("benefitSchedule");
        assertEquals(5, schedule.size());
        assertScheduleRow(schedule.get(0), 1, "10000.00", "10180.00", "0.00");
        assertScheduleRow(schedule.get(1), 2, "10000.00", "20543.24", "0.00");
        assertScheduleRow(schedule.get(2), 3, "10000.00", "31093.02", "0.00");
        assertScheduleRow(schedule.get(3), 4, "10000.00", "41832.69", "0.00");
        assertScheduleRow(schedule.get(4), 5, "10000.00", "52765.68", "52765.68");
        assertEquals(2, standard.get("coverages").size());
        assertMoney("52765.68", standard.get("coverages").get(0).get("benefitAmount"));
        assertEquals(6, standard.get("factors").size());

        Map<String, Object> tideFull = new java.util.LinkedHashMap<>();
        tideFull.put("product", "tide");
        tideFull.put("planId", "tide-standard");
        tideFull.put("age", 40);
        tideFull.put("gender", "FEMALE");
        tideFull.put("occupationClass", 3);
        tideFull.put("socialInsurance", false);
        tideFull.put("coveragePeriod", 5);
        tideFull.put("paymentPeriod", 5);
        tideFull.put("amount", 20000);
        JsonNode tideQuote = send(HttpMethod.POST, "/api/quote", tideFull, new HttpHeaders()).getBody();
        assertNotNull(tideQuote);
        assertMoney("1.040296", tideQuote.get("totalFactor"));
        assertMoney("20805.92", tideQuote.get("premium"));
        assertMoney("109783.85", tideQuote.get("maturity"));
        JsonNode tideSchedule = tideQuote.get("benefitSchedule");
        assertEquals(5, tideSchedule.size());
        assertScheduleRow(tideSchedule.get(0), 1, "20805.92", "21180.43", "0.00");
        assertScheduleRow(tideSchedule.get(4), 5, "20805.92", "109783.85", "109783.85");

        Map<String, Object> pine = new java.util.LinkedHashMap<>();
        pine.put("product", "pine");
        pine.put("planId", "pine-basic");
        pine.put("age", 50);
        pine.put("gender", "MALE");
        pine.put("occupationClass", 2);
        pine.put("socialInsurance", true);
        pine.put("coveragePeriod", 10);
        pine.put("paymentPeriod", 10);
        pine.put("amount", 10000);
        JsonNode pineQuote = send(HttpMethod.POST, "/api/quote", pine, new HttpHeaders()).getBody();
        assertNotNull(pineQuote);
        assertEquals("PENSION", pineQuote.get("kind").asText());
        assertEquals("SAVINGS", pineQuote.get("strategy").asText());
        assertMoney("1.0706", pineQuote.get("totalFactor"));
        assertMoney("10706.00", pineQuote.get("premium"));
        assertMoney("119572.26", pineQuote.get("maturity"));
        JsonNode pineSchedule = pineQuote.get("benefitSchedule");
        assertEquals(10, pineSchedule.size());
        assertScheduleRow(pineSchedule.get(0), 1, "10706.00", "10920.12", "0.00");
        assertScheduleRow(pineSchedule.get(9), 10, "10706.00", "119572.26", "119572.26");

        Map<String, Object> pinePlus = new java.util.LinkedHashMap<>();
        pinePlus.put("product", "pine");
        pinePlus.put("planId", "pine-plus");
        pinePlus.put("age", 30);
        pinePlus.put("gender", "MALE");
        pinePlus.put("occupationClass", 1);
        pinePlus.put("socialInsurance", true);
        pinePlus.put("coveragePeriod", 20);
        pinePlus.put("paymentPeriod", 20);
        pinePlus.put("amount", 10000);
        JsonNode pinePlusQuote = send(HttpMethod.POST, "/api/quote", pinePlus, new HttpHeaders()).getBody();
        assertNotNull(pinePlusQuote);
        assertMoney("0.9", pinePlusQuote.get("totalFactor"));
        assertMoney("9000.00", pinePlusQuote.get("premium"));
        assertMoney("233064.19", pinePlusQuote.get("maturity"));
        JsonNode pinePlusSchedule = pinePlusQuote.get("benefitSchedule");
        assertEquals(20, pinePlusSchedule.size());
        assertScheduleRow(pinePlusSchedule.get(0), 1, "9000.00", "9216.00", "0.00");
        assertScheduleRow(pinePlusSchedule.get(19), 20, "9000.00", "233064.19", "233064.19");

        assertBadRequest(Map.of("product", "pine", "planId", "pine-plus", "age", 30,
                "coveragePeriod", 10, "paymentPeriod", 20, "amount", 10000), "期间");
        assertBadRequest(Map.of("product", "tide", "planId", "tide-standard", "age", 26,
                "amount", 10500), "整数倍");
        assertBadRequest(Map.of("product", "tide", "planId", "tide-standard", "age", 26,
                "occupationClass", 4, "amount", 60000), "高危职业");
    }

    private void assertScheduleRow(JsonNode row, int year, String premiumPaid,
                                   String accumulatedValue, String maturityBenefit) {
        assertEquals(year, row.get("year").asInt());
        assertMoney(premiumPaid, row.get("premiumPaid"));
        assertMoney(accumulatedValue, row.get("accumulatedValue"));
        assertMoney(maturityBenefit, row.get("maturityBenefit"));
    }

    private void assertBadRequest(Map<String, Object> body, String reasonFragment) {
        ResponseEntity<JsonNode> response = send(HttpMethod.POST, "/api/quote", body, new HttpHeaders());
        assertEquals(400, response.getStatusCode().value(),
                body + " -> " + response.getBody());
        assertNotNull(response.getBody());
        String message = response.getBody().path("message").asText("");
        assertTrue(message.contains(reasonFragment),
                "message should contain [" + reasonFragment + "] but was [" + message + "]");
    }

    @Test
    void everySeededProductHasCompletePlansCoveragesAndFactorTable() {
        JsonNode list = get("/api/products", new HttpHeaders()).getBody();
        assertNotNull(list);
        for (JsonNode summary : list) {
            String productId = summary.get("id").asText();
            JsonNode detail = get("/api/products/" + productId, new HttpHeaders()).getBody();
            assertNotNull(detail, productId);
            JsonNode plans = detail.get("plans");
            assertTrue(plans.size() >= 2, productId + " should have at least two plans");
            for (JsonNode plan : plans) {
                String planId = plan.get("id").asText();
                assertTrue(plan.get("coverages").size() >= 2, planId + " should have multiple coverages");
                assertFalse(plan.get("periodOptions").isEmpty(), planId + " period options");
                Map<String, Set<String>> factorValues = new HashMap<>();
                for (JsonNode factor : plan.get("factors")) {
                    factorValues.computeIfAbsent(factor.get("dimension").asText(), key -> new HashSet<>())
                            .add(factor.get("value").asText());
                }
                for (String dimension : List.of("AGE_BAND", "GENDER", "OCCUPATION_CLASS",
                        "SOCIAL_INSURANCE", "COVERAGE_PERIOD", "PAYMENT_PERIOD")) {
                    assertTrue(factorValues.containsKey(dimension), planId + " missing " + dimension);
                }
                assertEquals(Set.of("MALE", "FEMALE"), factorValues.get("GENDER"), planId);
                assertEquals(Set.of("1", "2", "3", "4"), factorValues.get("OCCUPATION_CLASS"), planId);
                assertEquals(Set.of("YES", "NO"), factorValues.get("SOCIAL_INSURANCE"), planId);

                Set<String> coverageValues = new HashSet<>();
                Set<String> paymentValues = new HashSet<>();
                for (JsonNode period : plan.get("periodOptions")) {
                    coverageValues.add(String.valueOf(period.get("coveragePeriod").asInt()));
                    paymentValues.add(String.valueOf(period.get("paymentPeriod").asInt()));
                }
                assertTrue(factorValues.get("COVERAGE_PERIOD").containsAll(coverageValues), planId);
                assertTrue(factorValues.get("PAYMENT_PERIOD").containsAll(paymentValues), planId);

                for (int age = plan.get("ageMin").asInt(); age <= plan.get("ageMax").asInt(); age++) {
                    boolean covered = false;
                    for (String band : factorValues.get("AGE_BAND")) {
                        String[] parts = band.split("-");
                        if (parts.length == 2 && age >= Integer.parseInt(parts[0])
                                && age <= Integer.parseInt(parts[1])) {
                            covered = true;
                            break;
                        }
                    }
                    assertTrue(covered, planId + " uncovered age " + age);
                }
            }
        }
    }

    private ResponseEntity<JsonNode> get(String path, HttpHeaders headers) {
        return send(HttpMethod.GET, path, null, headers);
    }

    private ResponseEntity<JsonNode> send(HttpMethod method, String path, Object body, HttpHeaders headers) {
        HttpHeaders requestHeaders = new HttpHeaders();
        requestHeaders.addAll(headers);
        if (body != null) requestHeaders.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange(path, method, new HttpEntity<>(body, requestHeaders), JsonNode.class);
    }

    private void assertMoney(String expected, JsonNode actual) {
        assertNotNull(actual);
        assertTrue(actual.isNumber() || actual.isTextual(), actual.toString());
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()),
                "expected " + expected + " but was " + actual);
    }
}
