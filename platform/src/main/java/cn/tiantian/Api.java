package cn.tiantian;

import java.time.LocalDate;
import java.net.http.HttpClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api")
class Api {
    final Pricing pricing;
    final Products products;
    final Orders orders;
    final JdbcTemplate db;
    final RestClient agent;
    final String admin;
    final boolean sandbox;
    Api(Pricing pricing, Products products, Orders orders, JdbcTemplate db, @Value("${app.agent}") String url,
        @Value("${app.admin}") String admin, @Value("${app.sandbox}") boolean sandbox) {
        this.pricing = pricing;
        this.products = products;
        this.orders = orders;
        this.db = db;
        // Uvicorn 的 HTTP/1.1 入口不接受 h2c 升级，避免请求正文丢失。
        var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        this.agent = RestClient.builder().baseUrl(url)
            .requestFactory(new JdkClientHttpRequestFactory(client)).build();
        this.admin = admin;
        this.sandbox = sandbox;
    }
    @GetMapping("/products")
    List<Product> catalog() {
        return products.selectList(new QueryWrapper<Product>().eq("enabled", true).orderByAsc("id"));
    }
    @PutMapping("/products")
    void save(@RequestHeader("X-Admin") String key, @RequestBody Product p) {
        if (admin.isBlank() || !MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),admin.getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(FORBIDDEN);
        pricing.save(p);
    }
    @PostMapping("/quote")
    Pricing.Quote quote(@RequestBody Pricing.Input input) { return pricing.quote(input); }

    @PostMapping("/orders")
    @ResponseStatus(ACCEPTED)
    Orders.Order submit(@RequestHeader("X-Visitor") UUID visitor, @RequestHeader("Idempotency-Key") UUID key,
                        @RequestBody Pricing.Input input) { return orders.submit(visitor,key,input); }
    @GetMapping("/orders")
    List<Orders.Order> list(@RequestHeader("X-Visitor") UUID visitor) { return orders.list(visitor); }
    @PostMapping("/orders/{id}/simulate")
    Orders.Order pay(@RequestHeader("X-Visitor") UUID visitor,@PathVariable String id) {
        if (sandbox) throw new ResponseStatusException(FORBIDDEN);
        var order = orders.get(id, visitor);
        if (!orders.confirm(id, order.premium())) throw new ResponseStatusException(CONFLICT);
        return orders.get(id, visitor);
    }
    @GetMapping("/mode")
    Map<String,Boolean> mode() { return Map.of("sandbox",sandbox); }

    record Message(String text) {}
    @PostMapping("/chat")
    Object chat(@RequestHeader("X-Visitor") UUID visitor, @RequestBody Message message) {
        if (message.text == null || message.text.isBlank() || message.text.length() > 300)
            throw new ResponseStatusException(BAD_REQUEST);
        return agent.post().uri("/chat").body(Map.of("visitor",visitor,"text",message.text))
            .retrieve().body(Object.class);
    }

    record Visit(UUID id, String page, boolean member) {}
    @PostMapping("/events")
    void event(@RequestHeader("X-Visitor") UUID visitor, @RequestBody Visit v) {
        if (v.id == null || v.page == null || !v.page.matches("[a-z]{1,24}")) throw new ResponseStatusException(BAD_REQUEST);
        try {
            db.update("INSERT INTO visit VALUES(?,?,?,?,?)", v.id.toString(),visitor.toString(),
                v.member ? visitor.toString() : null, LocalDate.now().toString(), v.page);
        } catch (DuplicateKeyException repeated) { /* 同一事件只计一次 */ }
    }
    @GetMapping("/metrics")
    List<Map<String,Object>> metrics() {
        return db.queryForList("SELECT day_key,pv,uv,dau FROM daily ORDER BY day_key DESC LIMIT 7");
    }
}
