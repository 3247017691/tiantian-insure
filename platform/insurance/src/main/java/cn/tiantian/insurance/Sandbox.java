package cn.tiantian.insurance;

import cn.tiantian.common.api.RequestHeaders;
import cn.tiantian.common.domain.OrderState;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import com.alipay.api.AlipayApiException;
import com.alipay.api.AlipayClient;
import com.alipay.api.DefaultAlipayClient;
import com.alipay.api.internal.util.AlipaySignature;
import com.alipay.api.request.AlipayTradePagePayRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "app.sandbox", havingValue = "true")
class Sandbox {
    private final Orders orders;
    private final AlipayClient client;
    private final String appId, publicKey, notifyUrl, seller;

    Sandbox(
            Orders orders,
            @Value("${ALIPAY_APP_ID}") String appId,
            @Value("${ALIPAY_PRIVATE_KEY}") String privateKey,
            @Value("${ALIPAY_PUBLIC_KEY}") String publicKey,
            @Value("${ALIPAY_NOTIFY_URL}") String notifyUrl,
            @Value("${ALIPAY_SELLER_ID}") String seller) {
        this.orders = orders;
        this.appId = appId;
        this.publicKey = publicKey;
        this.notifyUrl = notifyUrl;
        this.seller = seller;
        client = new DefaultAlipayClient(
                "https://openapi-sandbox.dl.alipaydev.com/gateway.do",
                appId, privateKey, "json", "UTF-8", publicKey, "RSA2");
    }

    @PostMapping("/api/orders/{id}/sandbox")
    Map<String, String> pay(@PathVariable UUID id, @RequestHeader(RequestHeaders.X_VISITOR) UUID visitor)
            throws Exception {
        var order = orders.get(id.toString(), visitor);
        long mins = (order.expires() - System.currentTimeMillis()) / 60000;
        if (order.state() != OrderState.PENDING || mins < 1) throw new ApiException(ErrorCode.CONFLICT);
        var req = new AlipayTradePagePayRequest();
        req.setNotifyUrl(notifyUrl);
        req.setBizContent(new ObjectMapper().writeValueAsString(Map.of(
                "out_trade_no", order.id(),
                "total_amount", order.premium().toPlainString(),
                "subject", "天天有保虚构产品演示",
                "product_code", "FAST_INSTANT_TRADE_PAY",
                "timeout_express", mins + "m")));
        return Map.of("url", client.pageExecute(req, "GET").getBody());
    }

    @PostMapping("/api/alipay/notify")
    String notify(@RequestParam Map<String, String> form) {
        try {
            if (!AlipaySignature.rsaCheckV1(new HashMap<>(form), publicKey, "UTF-8", "RSA2")
                    || !appId.equals(form.get("app_id"))
                    || !seller.equals(form.get("seller_id"))
                    || !Set.of("TRADE_SUCCESS", "TRADE_FINISHED").contains(form.get("trade_status")))
                return "failure";
            BigDecimal paid = new BigDecimal(form.get("total_amount")).setScale(2);
            return orders.confirm(UUID.fromString(form.get("out_trade_no")).toString(), paid) ? "success" : "failure";
        } catch (AlipayApiException | RuntimeException invalid) {
            return "failure";
        }
    }
}
