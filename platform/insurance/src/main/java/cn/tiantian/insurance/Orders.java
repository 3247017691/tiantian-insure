package cn.tiantian.insurance;

import cn.tiantian.common.dispatch.OrderDispatcher;
import cn.tiantian.common.domain.OrderView;
import cn.tiantian.common.domain.QuoteRequest;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import cn.tiantian.common.lock.LockProvider;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class Orders {
    private static final RowMapper<OrderView> ROW = (r, i) -> new OrderView(
            r.getString("id"),
            r.getString("title"),
            r.getString("state"),
            r.getBigDecimal("premium"),
            r.getLong("expires"),
            r.getString("policy"));

    private final Pricing pricing;
    private final JdbcTemplate db;
    private final LockProvider locks;
    private final OrderDispatcher dispatcher;
    private final long ttl;

    Orders(
            Pricing pricing,
            JdbcTemplate db,
            LockProvider locks,
            OrderDispatcher dispatcher,
            @Value("${app.ttl}") long ttl) {
        this.pricing = pricing;
        this.db = db;
        this.locks = locks;
        this.dispatcher = dispatcher;
        this.ttl = ttl * 1000;
    }

    OrderView submit(UUID visitor, UUID key, QuoteRequest in) {
        try (var ignored = locks.acquire(visitor.toString(), key.toString())) {
            var quote = pricing.quote(in);
            long now = System.currentTimeMillis();
            String id = UUID.randomUUID().toString();
            try {
                db.update("""
                    INSERT INTO application_order (id,visitor,request_id,product_id,title,age,amount,premium,state,created,expires)
                    VALUES(?,?,?,?,?,?,?,?,'QUEUED',?,?)
                    """, id, visitor.toString(), key.toString(), in.product(), quote.name(), in.age(),
                        in.amount(), quote.premium(), now, now + ttl);
            } catch (DuplicateKeyException duplicate) {
                return db.query("""
                    SELECT * FROM application_order WHERE visitor=? AND request_id=? AND product_id=? AND age=? AND amount=?
                    """, ROW, visitor.toString(), key.toString(), in.product(), in.age(), in.amount())
                        .stream()
                        .findFirst()
                        .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "请求号已被其他参数使用"));
            }
            return get(id, visitor);
        }
    }

    // 未受理的记录同时作为发件箱，投递失败可重试，消费者使用状态条件去重。
    @Scheduled(fixedDelayString = "${app.poll:1500}")
    void dispatch() {
        long now = System.currentTimeMillis();
        db.update("UPDATE application_order SET state='CLOSED' WHERE state IN ('QUEUED','PENDING') AND expires<=?", now);
        for (String id : db.queryForList("SELECT id FROM application_order WHERE state='QUEUED' ORDER BY created LIMIT 100", String.class)) {
            dispatcher.dispatch(id);
        }
    }

    void accept(String id) {
        db.update("UPDATE application_order SET state='PENDING' WHERE id=? AND state='QUEUED' AND expires>?",
                id, System.currentTimeMillis());
    }

    OrderView get(String id, UUID visitor) {
        return db.query("SELECT * FROM application_order WHERE id=? AND visitor=?", ROW, id, visitor.toString())
                .stream()
                .findFirst()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    List<OrderView> list(UUID visitor) {
        return db.query("SELECT * FROM application_order WHERE visitor=? ORDER BY created DESC", ROW, visitor.toString());
    }

    // 支付确认和出单是同一条条件更新，关单任务与重复回调互斥。
    boolean confirm(String id, BigDecimal paid) {
        int changed = db.update("""
            UPDATE application_order SET state='ISSUED',policy=?
            WHERE id=? AND state='PENDING' AND premium=? AND expires>?
            """, "TT-" + id, id, paid, System.currentTimeMillis());
        return changed == 1 || db.queryForObject(
                        "SELECT COUNT(*) FROM application_order WHERE id=? AND state='ISSUED' AND premium=?",
                        Integer.class, id, paid) == 1;
    }
}
