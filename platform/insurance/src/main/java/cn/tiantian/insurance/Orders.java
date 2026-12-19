package cn.tiantian.insurance;

import cn.tiantian.common.dispatch.OrderDispatcher;
import cn.tiantian.common.domain.OrderView;
import cn.tiantian.common.domain.PricingSnapshot;
import cn.tiantian.common.domain.ProductKind;
import cn.tiantian.common.domain.QuoteParameters;
import cn.tiantian.common.domain.QuoteRequest;
import cn.tiantian.common.domain.QuoteResponse;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import cn.tiantian.common.lock.LockProvider;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

@Service
class Orders {
    private static final Logger log = LoggerFactory.getLogger(Orders.class);
    static final Set<String> STATES = Set.of("QUEUED", "PENDING", "UNDERWRITING_REVIEW", "ISSUED", "CLOSED");

    private record StoredOrder(
            String id,
            String visitor,
            String requestId,
            String productId,
            String title,
            int age,
            int amount,
            BigDecimal premium,
            String state,
            long created,
            long expires,
            String policy,
            String snapshotJson) {}

    private final Pricing pricing;
    private final RuleClient rules;
    private final JdbcTemplate db;
    private final LockProvider locks;
    private final OrderDispatcher dispatcher;
    private final ObjectMapper json;
    private final long ttl;
    private final RowMapper<StoredOrder> rows = (r, i) -> new StoredOrder(
            r.getString("id"),
            r.getString("visitor"),
            r.getString("request_id"),
            r.getString("product_id"),
            r.getString("title"),
            r.getInt("age"),
            r.getInt("amount"),
            r.getBigDecimal("premium"),
            r.getString("state"),
            r.getLong("created"),
            r.getLong("expires"),
            r.getString("policy"),
            r.getString("snapshot_json"));

    Orders(
            Pricing pricing,
            RuleClient rules,
            JdbcTemplate db,
            LockProvider locks,
            OrderDispatcher dispatcher,
            ObjectMapper json,
            @Value("${app.ttl}") long ttl) {
        this.pricing = pricing;
        this.rules = rules;
        this.db = db;
        this.locks = locks;
        this.dispatcher = dispatcher;
        this.json = json;
        this.ttl = ttl * 1000;
    }

    OrderView submit(UUID visitor, UUID key, QuoteRequest in) {
        try (var ignored = locks.acquire(visitor.toString(), key.toString())) {
            QuoteResponse quote = pricing.quote(in);
            String requestedUnderwritingId = normalizeUnderwritingId(in.underwritingId());
            PricingSnapshot.UnderwritingReference underwriting = null;
            String state = "QUEUED";
            if (requestedUnderwritingId != null) {
                RuleClient.UnderwritingRecord record = rules.find(requestedUnderwritingId)
                        .orElseThrow(() -> new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保记录不存在"));
                validateUnderwriting(visitor, quote.params(), requestedUnderwritingId, record);
                state = switch (record.decision()) {
                    case "APPROVED" -> "QUEUED";
                    case "MANUAL_REVIEW" -> "UNDERWRITING_REVIEW";
                    case "DECLINED" -> throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论为拒保，无法投保");
                    default -> throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY,
                            "核保结论无效: " + record.decision());
                };
                underwriting = reference(record, requestedUnderwritingId);
            }
            long now = System.currentTimeMillis();
            String id = UUID.randomUUID().toString();
            PricingSnapshot snapshot = snapshot(quote, underwriting, now);
            try {
                db.update("""
                    INSERT INTO application_order
                      (id,visitor,request_id,product_id,title,age,amount,premium,state,created,expires,snapshot_json)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                    """, id, visitor.toString(), key.toString(), quote.productId(), quote.name(),
                        quote.params().age(), quote.params().amount(), quote.premium(), state, now,
                        now + ttl, writeSnapshot(snapshot));
            } catch (DuplicateKeyException duplicate) {
                StoredOrder existing = findByRequest(visitor, key)
                        .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "请求号已被其他参数使用"));
                if (!sameSubmission(existing, quote.params(), requestedUnderwritingId)) {
                    throw new ApiException(ErrorCode.CONFLICT, "请求号已被其他参数使用");
                }
                return view(existing);
            }
            if ("QUEUED".equals(state)) dispatchOrder(id);
            return new OrderView(id, quote.name(), state, quote.premium(), now + ttl, null, snapshot);
        }
    }

    // 未受理的记录同时作为发件箱，本地轮询与 XXL-JOB 兜底扫描都调用这里；消费者用状态条件去重。
    void compensate() {
        long now = System.currentTimeMillis();
        db.update("UPDATE application_order SET state='CLOSED' "
                + "WHERE state IN ('QUEUED','PENDING') AND expires<=?", now);
        for (String id : db.queryForList(
                "SELECT id FROM application_order WHERE state='QUEUED' ORDER BY created LIMIT 100", String.class)) {
            try {
                dispatcher.dispatch(id);
            } catch (RuntimeException failure) {
                log.warn("重新投递待受理投保单失败，等待下次补偿扫描: order={}", id, failure);
            }
        }
    }

    void accept(String id) {
        int changed = db.update("UPDATE application_order SET state='PENDING' "
                + "WHERE id=? AND state='QUEUED' AND expires>?", id, System.currentTimeMillis());
        if (changed == 1) scheduleClose(id);
    }

    OrderView approve(String id) {
        long now = System.currentTimeMillis();
        int changed = db.update("""
            UPDATE application_order SET state='PENDING',expires=?
            WHERE id=? AND state='UNDERWRITING_REVIEW'
            """, now + ttl, id);
        if (changed == 0) throw transitionConflict(id, "仅待人工核保的投保单可审核通过");
        scheduleClose(id);
        return getById(id);
    }

    /** 延迟关单消息消费端使用：仅关闭仍处于 PENDING 且已到期的投保单，不覆盖 ISSUED。 */
    boolean closeIfPending(String id) {
        return db.update("""
            UPDATE application_order SET state='CLOSED'
            WHERE id=? AND state='PENDING' AND expires<=?
            """, id, System.currentTimeMillis()) == 1;
    }

    private void dispatchOrder(String id) {
        try {
            dispatcher.dispatch(id);
        } catch (RuntimeException failure) {
            // 消息投递失败时记录保持 QUEUED，由本地轮询/XXL-JOB 补偿扫描重试。
            log.warn("投保单投递失败，将由补偿扫描重试: order={}", id, failure);
        }
    }

    private void scheduleClose(String id) {
        try {
            dispatcher.scheduleClose(id);
        } catch (RuntimeException failure) {
            // 消息投递失败时由 XXL-JOB/本地轮询补偿扫描在到期后关单。
            log.warn("延迟关单消息投递失败，将由补偿扫描兜底: order={}", id, failure);
        }
    }

    OrderView reject(String id) {
        int changed = db.update(
                "UPDATE application_order SET state='CLOSED' WHERE id=? AND state='UNDERWRITING_REVIEW'", id);
        if (changed == 0) throw transitionConflict(id, "仅待人工核保的投保单可审核拒绝");
        return getById(id);
    }

    OrderView get(String id, UUID visitor) {
        return db.query("SELECT * FROM application_order WHERE id=? AND visitor=?", rows, id, visitor.toString())
                .stream()
                .findFirst()
                .map(this::view)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    List<OrderView> list(UUID visitor) {
        return db.query("SELECT * FROM application_order WHERE visitor=? ORDER BY created DESC",
                        rows, visitor.toString())
                .stream()
                .map(this::view)
                .toList();
    }

    List<OrderView> listByState(String state) {
        if (state == null || state.isBlank()) {
            return db.query("SELECT * FROM application_order ORDER BY created DESC", rows)
                    .stream()
                    .map(this::view)
                    .toList();
        }
        if (!STATES.contains(state)) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "投保单状态不正确: " + state);
        }
        return db.query("SELECT * FROM application_order WHERE state=? ORDER BY created DESC", rows, state)
                .stream()
                .map(this::view)
                .toList();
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

    private OrderView getById(String id) {
        return db.query("SELECT * FROM application_order WHERE id=?", rows, id)
                .stream()
                .findFirst()
                .map(this::view)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "投保单不存在"));
    }

    private ApiException transitionConflict(String id, String message) {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM application_order WHERE id=?", Integer.class, id);
        if (count == null || count == 0) {
            return new ApiException(ErrorCode.NOT_FOUND, "投保单不存在");
        }
        return new ApiException(ErrorCode.CONFLICT, message);
    }

    private java.util.Optional<StoredOrder> findByRequest(UUID visitor, UUID key) {
        return db.query("SELECT * FROM application_order WHERE visitor=? AND request_id=?",
                        rows, visitor.toString(), key.toString())
                .stream()
                .findFirst();
    }

    private boolean sameSubmission(StoredOrder existing, QuoteParameters params, String underwritingId) {
        PricingSnapshot stored = readSnapshot(existing.snapshotJson());
        if (stored == null) {
            return Objects.equals(existing.productId(), params.product())
                    && existing.age() == params.age()
                    && existing.amount() == params.amount();
        }
        String existingUnderwriting = stored.underwriting() == null
                ? null
                : stored.underwriting().underwritingId();
        return Objects.equals(stored.params(), params)
                && Objects.equals(existingUnderwriting, underwritingId);
    }

    private static String normalizeUnderwritingId(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "核保结论编号格式不正确");
        }
        try {
            return UUID.fromString(trimmed).toString();
        } catch (IllegalArgumentException invalid) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "核保结论编号格式不正确");
        }
    }

    private static void validateUnderwriting(
            UUID visitor, QuoteParameters params, String requestedId,
            RuleClient.UnderwritingRecord record) {
        if (!requestedId.equalsIgnoreCase(record.underwritingId())) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "核保规则服务返回记录编号不一致");
        }
        if (!visitor.toString().equalsIgnoreCase(record.visitorId())) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论不属于当前访客");
        }
        if (record.expiresAt() <= System.currentTimeMillis()) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论已过期");
        }
        if (!params.product().equals(record.productId())) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论产品与投保产品不一致");
        }
        if (params.age() != record.age()) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论年龄与投保年龄不一致");
        }
        if (params.occupationClass() != record.occupationClass()) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论职业等级与投保职业等级不一致");
        }
    }

    private static PricingSnapshot.UnderwritingReference reference(
            RuleClient.UnderwritingRecord record, String requestedId) {
        return new PricingSnapshot.UnderwritingReference(
                requestedId,
                record.visitorId(),
                record.productId(),
                record.age(),
                record.occupationClass(),
                Boolean.TRUE.equals(record.admitted()),
                record.diseases() == null ? List.of() : record.diseases(),
                record.decision(),
                record.matchedRules() == null ? List.of() : record.matchedRules(),
                record.summary() == null ? "" : record.summary(),
                record.createdAt() == null ? 0L : record.createdAt(),
                record.expiresAt());
    }

    private OrderView view(StoredOrder row) {
        return new OrderView(row.id(), row.title(), row.state(), row.premium(), row.expires(),
                row.policy(), readSnapshot(row.snapshotJson()));
    }

    private PricingSnapshot readSnapshot(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return json.readValue(raw, PricingSnapshot.class);
        } catch (JsonProcessingException unreadable) {
            throw new IllegalStateException("无法解析投保单快照", unreadable);
        }
    }

    private String writeSnapshot(PricingSnapshot snapshot) {
        try {
            return json.writeValueAsString(snapshot);
        } catch (JsonProcessingException unreadable) {
            throw new IllegalStateException("无法序列化投保单快照", unreadable);
        }
    }

    private static PricingSnapshot snapshot(
            QuoteResponse quote, PricingSnapshot.UnderwritingReference underwriting, long capturedAt) {
        return new PricingSnapshot(
                1,
                capturedAt,
                new PricingSnapshot.Product(
                        quote.productId(), quote.name(), quote.kind(), ProductKind.categoryOf(quote.kind())),
                new PricingSnapshot.Plan(
                        quote.planId(), quote.planName(), quote.strategy(), quote.rate(),
                        quote.waitDays(), quote.deductible()),
                quote.params(),
                quote.factors(),
                quote.totalFactor(),
                quote.premium(),
                quote.maturity(),
                quote.coverages(),
                quote.benefitSchedule(),
                underwriting);
    }
}
