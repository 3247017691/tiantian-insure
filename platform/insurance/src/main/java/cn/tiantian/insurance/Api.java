package cn.tiantian.insurance;

import cn.tiantian.common.api.RequestHeaders;
import cn.tiantian.common.domain.OrderView;
import cn.tiantian.common.domain.ProductDto;
import cn.tiantian.common.domain.QuoteRequest;
import cn.tiantian.common.domain.QuoteResponse;
import cn.tiantian.common.domain.VisitEvent;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.http.HttpStatus.ACCEPTED;

@RestController
@RequestMapping("/api")
class Api {
    final Pricing pricing;
    final Products products;
    final Orders orders;
    final JdbcTemplate db;
    final String admin;
    final boolean sandbox;

    Api(
            Pricing pricing,
            Products products,
            Orders orders,
            JdbcTemplate db,
            @Value("${app.admin}") String admin,
            @Value("${app.sandbox}") boolean sandbox) {
        this.pricing = pricing;
        this.products = products;
        this.orders = orders;
        this.db = db;
        this.admin = admin;
        this.sandbox = sandbox;
    }

    @GetMapping("/products")
    List<ProductDto> catalog() {
        return products.selectList(new QueryWrapper<Product>().eq("enabled", true).orderByAsc("id")).stream()
                .map(p -> new ProductDto(p.id, p.name, p.kind, p.rate, p.enabled))
                .toList();
    }

    @PutMapping("/products")
    void save(@RequestHeader(RequestHeaders.X_ADMIN) String key, @RequestBody ProductDto p) {
        if (admin.isBlank()
                || !MessageDigest.isEqual(
                        key.getBytes(StandardCharsets.UTF_8), admin.getBytes(StandardCharsets.UTF_8)))
            throw new ApiException(ErrorCode.FORBIDDEN);
        pricing.save(new Product(p.id(), p.name(), p.kind(), p.rate(), p.enabled()));
    }

    @PostMapping("/quote")
    QuoteResponse quote(@RequestBody QuoteRequest input) {
        return pricing.quote(input);
    }

    @PostMapping("/orders")
    @ResponseStatus(ACCEPTED)
    OrderView submit(
            @RequestHeader(RequestHeaders.X_VISITOR) UUID visitor,
            @RequestHeader(RequestHeaders.IDEMPOTENCY_KEY) UUID key,
            @RequestBody QuoteRequest input) {
        return orders.submit(visitor, key, input);
    }

    @GetMapping("/orders")
    List<OrderView> list(@RequestHeader(RequestHeaders.X_VISITOR) UUID visitor) {
        return orders.list(visitor);
    }

    @PostMapping("/orders/{id}/simulate")
    OrderView pay(@RequestHeader(RequestHeaders.X_VISITOR) UUID visitor, @PathVariable String id) {
        if (sandbox) throw new ApiException(ErrorCode.FORBIDDEN);
        var order = orders.get(id, visitor);
        if (!orders.confirm(id, order.premium())) throw new ApiException(ErrorCode.CONFLICT);
        return orders.get(id, visitor);
    }

    @GetMapping("/mode")
    Map<String, Boolean> mode() {
        return Map.of("sandbox", sandbox);
    }

    @PostMapping("/events")
    void event(@RequestHeader(RequestHeaders.X_VISITOR) UUID visitor, @RequestBody VisitEvent v) {
        if (v.id() == null || v.page() == null || !v.page().matches("[a-z]{1,24}"))
            throw new ApiException(ErrorCode.BAD_REQUEST);
        try {
            db.update("INSERT INTO visit VALUES(?,?,?,?,?)", v.id().toString(), visitor.toString(),
                    v.member() ? visitor.toString() : null, LocalDate.now().toString(), v.page());
        } catch (DuplicateKeyException repeated) { /* 同一事件只计一次 */ }
    }

    @GetMapping("/metrics")
    List<Map<String, Object>> metrics() {
        return db.queryForList("SELECT day_key,pv,uv,dau FROM daily ORDER BY day_key DESC LIMIT 7");
    }
}
