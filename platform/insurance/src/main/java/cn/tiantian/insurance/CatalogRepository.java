package cn.tiantian.insurance;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class CatalogRepository {
    private static final RowMapper<ProductRecord> PRODUCT = (r, i) -> new ProductRecord(
            r.getString("id"), r.getString("name"), r.getString("kind"),
            r.getString("underwriting_pack"), r.getBoolean("enabled"), r.getInt("sort_order"));

    private static final RowMapper<PlanRecord> PLAN = (r, i) -> new PlanRecord(
            r.getString("id"), r.getString("product_id"), r.getString("name"),
            r.getBoolean("enabled"), r.getBigDecimal("rate"), r.getInt("wait_days"),
            r.getBigDecimal("deductible"), r.getInt("amount_min"), r.getInt("amount_max"),
            r.getInt("amount_step"), r.getInt("age_min"), r.getInt("age_max"),
            r.getInt("occupation_max"),
            (Integer) r.getObject("high_risk_occupation", Integer.class),
            (Integer) r.getObject("high_risk_amount_cap", Integer.class),
            r.getInt("sort_order"));

    private static final RowMapper<CoverageRecord> COVERAGE = (r, i) -> new CoverageRecord(
            r.getString("id"), r.getString("plan_id"), r.getString("name"),
            r.getString("description"), r.getBigDecimal("benefit_ratio"), r.getInt("sort_order"));

    private static final RowMapper<PeriodRecord> PERIOD = (r, i) -> new PeriodRecord(
            r.getInt("coverage_period"), r.getInt("payment_period"), r.getInt("sort_order"));

    private static final RowMapper<FactorRecord> FACTOR = (r, i) -> new FactorRecord(
            r.getString("dimension"), r.getString("factor_value"), r.getBigDecimal("multiplier"));

    private final JdbcTemplate db;

    CatalogRepository(JdbcTemplate db) {
        this.db = db;
    }

    Optional<ProductRecord> findProduct(String id) {
        return db.query("SELECT * FROM product WHERE id=?", PRODUCT, id).stream().findFirst();
    }

    List<ProductRecord> listProducts(boolean enabledOnly) {
        return enabledOnly
                ? db.query("SELECT * FROM product WHERE enabled=true ORDER BY sort_order,id", PRODUCT)
                : db.query("SELECT * FROM product ORDER BY sort_order,id", PRODUCT);
    }

    Optional<PlanRecord> findPlan(String id) {
        return db.query("SELECT * FROM product_plan WHERE id=?", PLAN, id).stream().findFirst();
    }

    List<PlanRecord> listPlans(String productId, boolean enabledOnly) {
        return enabledOnly
                ? db.query("SELECT * FROM product_plan WHERE product_id=? AND enabled=true ORDER BY sort_order,id",
                        PLAN, productId)
                : db.query("SELECT * FROM product_plan WHERE product_id=? ORDER BY sort_order,id",
                        PLAN, productId);
    }

    List<CoverageRecord> listCoverages(String planId) {
        return db.query("SELECT * FROM coverage WHERE plan_id=? ORDER BY sort_order,id", COVERAGE, planId);
    }

    List<PeriodRecord> listPeriods(String planId) {
        return db.query("SELECT * FROM plan_period WHERE plan_id=? ORDER BY sort_order,coverage_period,payment_period",
                PERIOD, planId);
    }

    List<FactorRecord> listFactors(String planId) {
        return db.query("SELECT * FROM plan_factor WHERE plan_id=?", FACTOR, planId).stream()
                .sorted(FactorDimensions.comparator())
                .toList();
    }

    void insertProduct(ProductRecord p) {
        db.update("""
                INSERT INTO product(id,name,kind,underwriting_pack,enabled,sort_order)
                VALUES(?,?,?,?,?,?)
                """, p.id(), p.name(), p.kind(), p.underwritingPack(), p.enabled(), p.sortOrder());
    }

    void updateProduct(ProductRecord p) {
        db.update("""
                UPDATE product SET name=?, kind=?, underwriting_pack=?, enabled=? WHERE id=?
                """, p.name(), p.kind(), p.underwritingPack(), p.enabled(), p.id());
    }

    int nextProductSortOrder() {
        Integer max = db.queryForObject("SELECT COALESCE(MAX(sort_order),0) FROM product", Integer.class);
        return (max == null ? 0 : max) + 1;
    }

    int nextPlanSortOrder(String productId) {
        Integer max = db.queryForObject(
                "SELECT COALESCE(MAX(sort_order),0) FROM product_plan WHERE product_id=?",
                Integer.class, productId);
        return (max == null ? 0 : max) + 1;
    }

    void updatePlan(PlanRecord p) {
        db.update("""
                UPDATE product_plan SET product_id=?, name=?, enabled=?, rate=?, wait_days=?, deductible=?,
                  amount_min=?, amount_max=?, amount_step=?, age_min=?, age_max=?, occupation_max=?,
                  high_risk_occupation=?, high_risk_amount_cap=?, sort_order=? WHERE id=?
                """, p.productId(), p.name(), p.enabled(), p.rate(), p.waitDays(), p.deductible(),
                p.amountMin(), p.amountMax(), p.amountStep(), p.ageMin(), p.ageMax(), p.occupationMax(),
                p.highRiskOccupation(), p.highRiskAmountCap(), p.sortOrder(), p.id());
    }

    void updatePlanRate(String planId, java.math.BigDecimal rate) {
        db.update("UPDATE product_plan SET rate=? WHERE id=?", rate, planId);
    }

    void updatePlanEnabled(String planId, boolean enabled) {
        db.update("UPDATE product_plan SET enabled=? WHERE id=?", enabled, planId);
    }

    void deleteCoverages(String planId) {
        db.update("DELETE FROM coverage WHERE plan_id=?", planId);
    }

    void deletePeriods(String planId) {
        db.update("DELETE FROM plan_period WHERE plan_id=?", planId);
    }

    void upsertFactor(String planId, FactorRecord f) {
        int updated = db.update(
                "UPDATE plan_factor SET multiplier=? WHERE plan_id=? AND dimension=? AND factor_value=?",
                f.multiplier(), planId, f.dimension(), f.value());
        if (updated == 0) insertFactor(planId, f);
    }

    void insertPlan(PlanRecord p) {
        db.update("""
                INSERT INTO product_plan(id,product_id,name,enabled,rate,wait_days,deductible,amount_min,amount_max,
                  amount_step,age_min,age_max,occupation_max,high_risk_occupation,high_risk_amount_cap,sort_order)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, p.id(), p.productId(), p.name(), p.enabled(), p.rate(), p.waitDays(), p.deductible(),
                p.amountMin(), p.amountMax(), p.amountStep(), p.ageMin(), p.ageMax(), p.occupationMax(),
                p.highRiskOccupation(), p.highRiskAmountCap(), p.sortOrder());
    }

    void insertCoverage(CoverageRecord c) {
        db.update("""
                INSERT INTO coverage(id,plan_id,name,description,benefit_ratio,sort_order)
                VALUES(?,?,?,?,?,?)
                """, c.id(), c.planId(), c.name(), c.description(), c.benefitRatio(), c.sortOrder());
    }

    void insertPeriod(String planId, PeriodRecord p) {
        db.update("""
                INSERT INTO plan_period(plan_id,coverage_period,payment_period,sort_order)
                VALUES(?,?,?,?)
                """, planId, p.coveragePeriod(), p.paymentPeriod(), p.sortOrder());
    }

    void insertFactor(String planId, FactorRecord f) {
        db.update("""
                INSERT INTO plan_factor(plan_id,dimension,factor_value,multiplier)
                VALUES(?,?,?,?)
                """, planId, f.dimension(), f.value(), f.multiplier());
    }
}
