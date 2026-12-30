package cn.tiantian.rule;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** 核保结论记录持久化：只追加不可变记录，按核保编号查询。 */
@Repository
class UnderwritingRepository {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final RowMapper<UnderwritingRecord> rowMapper;

    UnderwritingRepository(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
        this.rowMapper = (row, index) -> new UnderwritingRecord(
                row.getString("underwriting_id"),
                row.getString("visitor_id"),
                row.getString("product_id"),
                row.getInt("age"),
                row.getInt("occupation_class"),
                row.getBoolean("admitted"),
                readList(row.getString("diseases_json")),
                row.getString("decision"),
                readList(row.getString("matched_rules_json")),
                row.getString("summary"),
                row.getLong("created_at"),
                row.getLong("expires_at"));
    }

    void insert(UnderwritingRecord record) {
        db.update("""
                INSERT INTO underwriting_record
                  (underwriting_id, visitor_id, product_id, age, occupation_class, admitted,
                   diseases_json, decision, matched_rules_json, summary, created_at, expires_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                record.underwritingId(),
                record.visitorId(),
                record.productId(),
                record.age(),
                record.occupationClass(),
                record.admitted(),
                writeList(record.diseases()),
                record.decision(),
                writeList(record.matchedRules()),
                record.summary(),
                record.createdAt(),
                record.expiresAt());
    }

    Optional<UnderwritingRecord> find(String underwritingId) {
        return db.query(
                        "SELECT * FROM underwriting_record WHERE underwriting_id=?",
                        rowMapper,
                        underwritingId)
                .stream()
                .findFirst();
    }

    private String writeList(List<String> values) {
        try {
            return json.writeValueAsString(values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法序列化核保记录字段", e);
        }
    }

    private List<String> readList(String value) {
        if (value == null || value.isBlank()) return List.of();
        try {
            return json.readValue(value, new TypeReference<List<String>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法解析核保记录字段", e);
        }
    }
}
