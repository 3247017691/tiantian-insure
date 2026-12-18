package cn.tiantian.insurance;

import cn.tiantian.common.domain.QuoteRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLDecoder;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.sandbox=true",
            "spring.datasource.url=jdbc:h2:mem:payment;MODE=MySQL;DATABASE_TO_LOWER=TRUE"
        })
class SandboxTest {
    private static final String APP = "test-app";
    private static final String SELLER = "test-merchant";
    private static final KeyPair merchant = generate();
    private static final KeyPair gateway = generate();

    // 两端独立生成密钥。测试不把密钥写入文件，也不向外部网关发送请求。
    private static KeyPair generate() {
        try {
            var gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @DynamicPropertySource
    static void credentials(DynamicPropertyRegistry props) {
        props.add("ALIPAY_APP_ID", () -> APP);
        props.add("ALIPAY_SELLER_ID", () -> SELLER);
        props.add("ALIPAY_NOTIFY_URL", () -> "https://example.invalid/api/alipay/notify");
        props.add("ALIPAY_PRIVATE_KEY", () -> Base64.getEncoder().encodeToString(merchant.getPrivate().getEncoded()));
        props.add("ALIPAY_PUBLIC_KEY", () -> Base64.getEncoder().encodeToString(gateway.getPublic().getEncoded()));
    }

    @Autowired Orders orders;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    private final UUID visitor = UUID.randomUUID();

    private String pending() {
        var order = orders.submit(visitor, UUID.randomUUID(), new QuoteRequest("harbor", 28, 300000));
        orders.accept(order.id());
        return order.id();
    }

    private static byte[] canonical(Map<String, String> fields) {
        return new TreeMap<>(fields).entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"))
                .getBytes(UTF_8);
    }

    @Test
    void sdkSignsCorrectAmountAndRestrictsSimulation() throws Exception {
        String id = pending();
        String path = "/api/orders/" + id;
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Visitor", visitor.toString());
        var request = new HttpEntity<>(headers);
        assertEquals(HttpStatus.FORBIDDEN, http.postForEntity(path + "/simulate", request, String.class).getStatusCode());
        var response = http.postForEntity(path + "/sandbox", request, String.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        var url = URI.create(json.readTree(response.getBody()).get("url").asText());
        assertEquals("https", url.getScheme());
        assertEquals("openapi-sandbox.dl.alipaydev.com", url.getHost());
        Map<String, String> fields = new HashMap<>();
        for (String pair : url.getRawQuery().split("&")) {
            String[] parts = pair.split("=", 2);
            fields.put(parts[0], URLDecoder.decode(parts[1], UTF_8));
        }
        assertEquals("RSA2", fields.get("sign_type"));
        assertEquals("alipay.trade.page.pay", fields.get("method"));
        var biz = json.readTree(fields.get("biz_content"));
        assertEquals(id, biz.get("out_trade_no").asText());
        assertEquals("360.00", biz.get("total_amount").asText());
        var verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(merchant.getPublic());
        byte[] signature = Base64.getDecoder().decode(fields.remove("sign"));
        verifier.update(canonical(fields));
        assertTrue(verifier.verify(signature));
        assertEquals("PENDING", orders.get(id, visitor).state());
    }

    private String callback(Map<String, String> fields, boolean tamper) throws Exception {
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(gateway.getPrivate());
        signer.update(canonical(fields));
        var form = new LinkedMultiValueMap<String, String>();
        fields.forEach(form::add);
        form.add("sign", Base64.getEncoder().encodeToString(signer.sign()));
        form.add("sign_type", "RSA2");
        if (tamper) form.set("trade_no", "tampered");
        return http.postForObject("/api/alipay/notify", form, String.class);
    }

    @Test
    void onlyValidNotificationIssuesOnce() throws Exception {
        String id = pending();
        var fields = Map.of(
                "app_id", APP,
                "seller_id", SELLER,
                "trade_no", "test-trade",
                "out_trade_no", id,
                "total_amount", "360.00",
                "trade_status", "TRADE_SUCCESS");
        assertEquals("failure", callback(fields, true));
        for (var pair : Map.of(
                        "app_id", "wrong",
                        "seller_id", "wrong",
                        "trade_status", "WAIT_BUYER_PAY",
                        "total_amount", "0.01",
                        "out_trade_no", UUID.randomUUID().toString())
                .entrySet()) {
            var invalid = new HashMap<>(fields);
            invalid.put(pair.getKey(), pair.getValue());
            assertEquals("failure", callback(invalid, false));
        }
        assertNull(orders.get(id, visitor).policy());
        assertEquals("success", callback(fields, false));
        String policy = orders.get(id, visitor).policy();
        assertNotNull(policy);
        assertEquals("success", callback(fields, false));
        assertEquals(policy, orders.get(id, visitor).policy());
    }
}
