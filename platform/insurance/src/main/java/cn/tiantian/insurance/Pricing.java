package cn.tiantian.insurance;

import cn.tiantian.common.domain.QuoteRequest;
import cn.tiantian.common.domain.QuoteResponse;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
class Pricing {
    private interface Strategy {
        QuoteResponse calculate(Product p, BigDecimal amount, BigDecimal factor);
    }

    private final Products products;
    private final Map<String, Strategy> routes = Map.of(
            "HEALTH", this::protection, "LIFE", this::protection, "SAVING", this::saving);

    Pricing(Products products) {
        this.products = products;
    }

    QuoteResponse quote(QuoteRequest in) {
        Product p = in.product() == null ? null : products.selectById(in.product());
        if (p == null || !Boolean.TRUE.equals(p.enabled)) throw new ApiException(ErrorCode.NOT_FOUND);
        Strategy strategy = routes.get(p.kind);
        int max = p.kind.equals("SAVING") ? 100000 : 1000000;
        if (in.age() < 18 || in.age() > 60 || in.amount() < 1000 || in.amount() > max || in.amount() % 1000 != 0)
            throw new ApiException(ErrorCode.BAD_REQUEST, "请检查演示年龄和投保金额");
        BigDecimal factor = new BigDecimal(in.age() <= 30 ? "1" : in.age() <= 45 ? "1.5" : "2.4");
        return strategy.calculate(p, BigDecimal.valueOf(in.amount()), factor);
    }

    void save(Product p) {
        if (p.id == null || !p.id.matches("[a-z][a-z0-9-]{1,39}") || p.name == null ||
                p.name.isBlank() || p.name.length() > 64 || p.kind == null || !routes.containsKey(p.kind)
                || p.enabled == null || p.rate == null || p.rate.signum() <= 0 || p.rate.scale() > 6
                || p.rate.compareTo(new BigDecimal("0.1")) > 0)
            throw new ApiException(ErrorCode.BAD_REQUEST);
        if (products.selectById(p.id) == null) products.insert(p);
        else products.updateById(p);
    }

    private QuoteResponse protection(Product p, BigDecimal amount, BigDecimal factor) {
        return new QuoteResponse(p.name, money(amount.multiply(p.rate).multiply(factor)), null);
    }

    // 五年演示，每个保单年度初缴费，年末按示例利率累积。
    private QuoteResponse saving(Product p, BigDecimal amount, BigDecimal ignored) {
        BigDecimal value = BigDecimal.ZERO;
        for (int year = 1; year <= 5; year++)
            value = value.add(amount).multiply(BigDecimal.ONE.add(p.rate));
        return new QuoteResponse(p.name, money(amount), money(value));
    }

    private static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
