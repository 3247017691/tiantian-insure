package cn.tiantian.insurance;

import cn.tiantian.common.dispatch.OrderDispatcher;
import cn.tiantian.common.domain.OrderState;
import cn.tiantian.common.domain.OrderView;
import cn.tiantian.common.domain.PricingSnapshot;
import cn.tiantian.common.domain.QuoteParameters;
import cn.tiantian.common.domain.QuoteRequest;
import cn.tiantian.common.domain.QuoteResponse;
import cn.tiantian.common.domain.UnderwritingDecision;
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
    static final Set<String> STATES = OrderState.CODES;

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

    /** 核保校验关注的投保主体字段，统一来自当前访客/试算参数与不可变核保记录。 */
    private record UnderwritingSubject(
            String visitorId, String productId, int age, int occupationClass) {
        static UnderwritingSubject of(UUID visitor, QuoteParameters params) {
            return new UnderwritingSubject(
                    visitor.toString(), params.product(), params.age(), params.occupationClass());
        }

        static UnderwritingSubject of(RuleClient.UnderwritingRecord record) {
            return new UnderwritingSubject(
                    record.visitorId(), record.productId(), record.age(), record.occupationClass());
        }
    }

    private final Pricing pricing;
    private final RuleClient rules;
    private final JdbcTemplate db;
    private final LockProvider locks;
    private final OrderDispatcher dispatcher;
    private final ObjectMapper json;
    private final long ttl;
    private final long reviewTtl;
    private final boolean syncAccept;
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
            @Value("${app.ttl}") long ttl,
            @Value("${app.review-ttl:86400}") long reviewTtl,
            @Value("${app.sync-accept:false}") boolean syncAccept) {
        if (ttl <= 0 || reviewTtl <= 0) {
            throw new IllegalStateException("app.ttl 与 app.review-ttl 必须为正数");
        }
        this.pricing = pricing;
        this.rules = rules;
        this.db = db;
        this.locks = locks;
        this.dispatcher = dispatcher;
        this.json = json;
        this.ttl = ttl * 1000;
        this.reviewTtl = reviewTtl * 1000;
        this.syncAccept = syncAccept;
    }

    OrderView submit(UUID visitor, UUID key, QuoteRequest in) {
        try (var ignored = locks.acquire(visitor.toString(), key.toString())) {
            QuoteResponse quote = pricing.quote(in);
            String requestedUnderwritingId = normalizeUnderwritingId(in.underwritingId());
            PricingSnapshot.UnderwritingReference underwriting = null;
            OrderState state = OrderState.QUEUED;
            if (requestedUnderwritingId != null) {
                RuleClient.UnderwritingRecord record = rules.find(requestedUnderwritingId)
                        .orElseThrow(() -> new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保记录不存在"));
                validateUnderwriting(visitor, quote.params(), requestedUnderwritingId, record);
                UnderwritingDecision decision = UnderwritingDecision.parse(record.decision())
                        .orElseThrow(() -> new ApiException(
                                ErrorCode.UNPROCESSABLE_ENTITY, "核保结论无效: " + record.decision()));
                state = switch (decision) {
                    case APPROVED -> OrderState.QUEUED;
                    case MANUAL_REVIEW -> OrderState.UNDERWRITING_REVIEW;
                    case DECLINED -> throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论为拒保，无法投保");
                };
                underwriting = reference(record, requestedUnderwritingId, decision);
            }
            long now = System.currentTimeMillis();
            long expires = now + (state == OrderState.UNDERWRITING_REVIEW ? reviewTtl : ttl);
            String id = UUID.randomUUID().toString();
            PricingSnapshot snapshot = PricingSnapshot.fromQuote(quote, underwriting, now);
            String stateCode = state.name();
            try {
                db.update("""
                    INSERT INTO application_order
                      (id,visitor,request_id,product_id,title,age,amount,premium,state,created,expires,snapshot_json)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                    """, id, visitor.toString(), key.toString(), quote.productId(), quote.name(),
                        quote.params().age(), quote.params().amount(), quote.premium(), stateCode, now,
                        expires, writeSnapshot(snapshot));
            } catch (DuplicateKeyException duplicate) {
                StoredOrder existing = findByRequest(visitor, key)
                        .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "请求号已被其他参数使用"));
                if (!sameSubmission(existing, quote.params(), requestedUnderwritingId)) {
                    throw new ApiException(ErrorCode.CONFLICT, "请求号已被其他参数使用");
                }
                return view(existing);
            }
            if (state == OrderState.QUEUED) {
                if (syncAccept) {
                    OrderState resolved = accept(id) ? OrderState.PENDING : get(id, visitor).state();
                    return new OrderView(id, quote.name(), resolved,
                            quote.premium(), expires, null, snapshot);
                }
                dispatchOrder(id);
            }
            return new OrderView(id, quote.name(), state, quote.premium(), expires, null, snapshot);
        }
    }

    // QUEUED 记录同时作为发件箱，本地轮询与 XXL-JOB 兜底扫描都调用这里；消费者用状态条件去重。
    void compensate() {
        long now = System.currentTimeMillis();
        db.update("""
            UPDATE application_order SET state=?
            WHERE state IN (?,?,?) AND expires<=?
            """, OrderState.CLOSED.name(), OrderState.QUEUED.name(), OrderState.PENDING.name(),
                OrderState.UNDERWRITING_REVIEW.name(), now);
        for (String id : db.queryForList(
                "SELECT id FROM application_order WHERE state=? ORDER BY created LIMIT 100",
                String.class, OrderState.QUEUED.name())) {
            try {
                dispatcher.dispatch(id);
            } catch (RuntimeException failure) {
                log.warn("重新投递 QUEUED 投保单失败，等待下次补偿扫描: order={}", id, failure);
            }
        }
    }

    boolean accept(String id) {
        int changed = db.update("""
            UPDATE application_order SET state=?
            WHERE id=? AND state=? AND expires>?
            """, OrderState.PENDING.name(), id, OrderState.QUEUED.name(), System.currentTimeMillis());
        if (changed == 1) scheduleClose(id);
        return changed == 1;
    }

    OrderView approve(String id) {
        long now = System.currentTimeMillis();
        int changed = db.update("""
            UPDATE application_order SET state=?,expires=?
            WHERE id=? AND state=? AND expires>?
            """, OrderState.PENDING.name(), now + ttl, id, OrderState.UNDERWRITING_REVIEW.name(), now);
        if (changed == 0) {
            closeExpiredReview(id);
            throw transitionConflict(id, "仅未过期的 UNDERWRITING_REVIEW 投保单可审核通过");
        }
        scheduleClose(id);
        return getById(id);
    }

    /** 延迟关单消息消费端使用：仅关闭仍处于 PENDING 且已到期的投保单，不覆盖 ISSUED。 */
    boolean closeIfPending(String id) {
        return db.update("""
            UPDATE application_order SET state=?
            WHERE id=? AND state=? AND expires<=?
            """, OrderState.CLOSED.name(), id, OrderState.PENDING.name(),
                System.currentTimeMillis()) == 1;
    }

    private void closeExpiredReview(String id) {
        db.update("""
            UPDATE application_order SET state=?
            WHERE id=? AND state=? AND expires<=?
            """, OrderState.CLOSED.name(), id, OrderState.UNDERWRITING_REVIEW.name(),
                System.currentTimeMillis());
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
        int changed = db.update("""
            UPDATE application_order SET state=?
            WHERE id=? AND state=?
            """, OrderState.CLOSED.name(), id, OrderState.UNDERWRITING_REVIEW.name());
        if (changed == 0) throw transitionConflict(id, "仅 UNDERWRITING_REVIEW 的投保单可审核拒绝");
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
        if (!OrderState.isValid(state)) {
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
            UPDATE application_order SET state=?,policy=?
            WHERE id=? AND state=? AND premium=? AND expires>?
            """, OrderState.ISSUED.name(), "TT-" + id, id, OrderState.PENDING.name(), paid,
                System.currentTimeMillis());
        return changed == 1 || db.queryForObject(
                        "SELECT COUNT(*) FROM application_order WHERE id=? AND state=? AND premium=?",
                        Integer.class, id, OrderState.ISSUED.name(), paid) == 1;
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
        UnderwritingSubject expected = UnderwritingSubject.of(visitor, params);
        UnderwritingSubject actual = UnderwritingSubject.of(record);
        if (!expected.visitorId().equalsIgnoreCase(actual.visitorId())) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论不属于当前访客");
        }
        if (record.expiresAt() <= System.currentTimeMillis()) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论已过期");
        }
        if (!expected.productId().equals(actual.productId())) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论产品与投保产品不一致");
        }
        if (expected.age() != actual.age()) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论年龄与投保年龄不一致");
        }
        if (expected.occupationClass() != actual.occupationClass()) {
            throw new ApiException(ErrorCode.UNPROCESSABLE_ENTITY, "核保结论职业等级与投保职业等级不一致");
        }
    }

    private static PricingSnapshot.UnderwritingReference reference(
            RuleClient.UnderwritingRecord record, String requestedId, UnderwritingDecision decision) {
        return new PricingSnapshot.UnderwritingReference(
                requestedId,
                record.visitorId(),
                record.productId(),
                record.age(),
                record.occupationClass(),
                Boolean.TRUE.equals(record.admitted()),
                record.diseases() == null ? List.of() : record.diseases(),
                decision,
                record.matchedRules() == null ? List.of() : record.matchedRules(),
                record.summary() == null ? "" : record.summary(),
                record.createdAt() == null ? 0L : record.createdAt(),
                record.expiresAt());
    }

    private OrderView view(StoredOrder row) {
        return new OrderView(row.id(), row.title(), OrderState.valueOf(row.state()),
                row.premium(), row.expires(), row.policy(), readSnapshot(row.snapshotJson()));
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
}
