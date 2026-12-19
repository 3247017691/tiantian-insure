package cn.tiantian.insurance;

import cn.tiantian.common.domain.QuoteParameters;
import cn.tiantian.common.domain.QuoteRequest;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 第 2 步：解析方案并校验投保参数，非法输入返回 400 与可读原因。 */
@Component
class ParameterPreprocessor {
    private static final Set<String> GENDERS = Set.of("MALE", "FEMALE");

    private final CatalogRepository catalog;

    ParameterPreprocessor(CatalogRepository catalog) {
        this.catalog = catalog;
    }

    PlanRecord resolvePlan(ProductRecord product, QuoteRequest input) {
        if (input.planId() != null && !input.planId().isBlank()) {
            PlanRecord plan = catalog.findPlan(input.planId())
                    .orElseThrow(() -> bad("保障方案不存在: " + input.planId()));
            if (!plan.productId().equals(product.id())) {
                throw bad("保障方案不属于当前产品: " + input.planId());
            }
            if (!plan.enabled()) {
                throw bad("保障方案已停用: " + input.planId());
            }
            return plan;
        }
        return catalog.listPlans(product.id(), true).stream()
                .findFirst()
                .orElseThrow(() -> bad("产品暂无可售保障方案"));
    }

    QuoteParameters preprocess(PlanRecord plan, QuoteRequest input) {
        if (input.age() == null) throw bad("请填写投保年龄");
        int age = input.age();
        if (age < plan.ageMin() || age > plan.ageMax()) {
            throw bad("投保年龄需在 " + plan.ageMin() + " 至 " + plan.ageMax() + " 岁之间");
        }

        if (input.amount() == null) throw bad("请填写保额或年缴金额");
        int amount = input.amount();
        if (amount < plan.amountMin() || amount > plan.amountMax()) {
            throw bad("保额/年缴金额需在 " + plan.amountMin() + " 至 " + plan.amountMax() + " 元之间");
        }
        if (amount % plan.amountStep() != 0) {
            throw bad("保额/年缴金额需为 " + plan.amountStep() + " 元的整数倍");
        }

        String gender = input.gender() == null || input.gender().isBlank()
                ? "MALE"
                : input.gender().trim().toUpperCase(Locale.ROOT);
        if (!GENDERS.contains(gender)) {
            throw bad("性别取值应为 MALE 或 FEMALE");
        }

        int occupationClass = input.occupationClass() == null ? 1 : input.occupationClass();
        if (occupationClass < 1 || occupationClass > 4) {
            throw bad("职业等级需为 1 至 4");
        }
        if (occupationClass > plan.occupationMax()) {
            throw bad("职业等级 " + occupationClass + " 超出该保障方案上限 " + plan.occupationMax());
        }
        if (plan.highRiskOccupation() != null && plan.highRiskAmountCap() != null
                && occupationClass >= plan.highRiskOccupation()
                && amount > plan.highRiskAmountCap()) {
            throw bad("高危职业（职业等级 " + plan.highRiskOccupation() + " 级及以上）保额上限为 "
                    + plan.highRiskAmountCap() + " 元");
        }

        boolean socialInsurance = input.socialInsurance() == null || input.socialInsurance();
        List<PeriodRecord> periods = catalog.listPeriods(plan.id());
        if (periods.isEmpty()) throw bad("保障方案未配置保障期与缴费期组合");

        int coveragePeriod;
        int paymentPeriod;
        if (input.coveragePeriod() == null && input.paymentPeriod() == null) {
            coveragePeriod = periods.get(0).coveragePeriod();
            paymentPeriod = periods.get(0).paymentPeriod();
        } else if (input.coveragePeriod() == null || input.paymentPeriod() == null) {
            throw bad("请同时指定保障期间与缴费期间");
        } else {
            coveragePeriod = input.coveragePeriod();
            paymentPeriod = input.paymentPeriod();
            boolean legal = periods.stream().anyMatch(p ->
                    p.coveragePeriod() == coveragePeriod && p.paymentPeriod() == paymentPeriod);
            if (!legal) {
                throw bad("保障期间与缴费期间组合不受支持: 保障 " + coveragePeriod + " 年 / 缴费 "
                        + paymentPeriod + " 年");
            }
        }

        return new QuoteParameters(plan.productId(), plan.id(), age, gender, occupationClass,
                socialInsurance, coveragePeriod, paymentPeriod, amount);
    }

    private static ApiException bad(String message) {
        return new ApiException(ErrorCode.BAD_REQUEST, message);
    }
}
