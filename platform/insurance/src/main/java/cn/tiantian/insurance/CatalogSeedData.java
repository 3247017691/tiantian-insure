package cn.tiantian.insurance;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 内置六款原创虚构产品目录与完整多维试算因子表，参数与 docs/catalog.md 保持一致。 */
final class CatalogSeedData {
    record SeedProduct(String id, String name, String kind, String underwritingPack, int sortOrder,
                       List<SeedPlan> plans) {}

    record SeedPlan(
            String id,
            String name,
            boolean enabled,
            String rate,
            int waitDays,
            String deductible,
            int amountMin,
            int amountMax,
            int amountStep,
            int ageMin,
            int ageMax,
            int occupationMax,
            Integer highRiskOccupation,
            Integer highRiskAmountCap,
            int sortOrder,
            List<SeedCoverage> coverages,
            List<SeedPeriod> periods,
            List<SeedFactor> factors) {
        SeedPlan withFactors(List<SeedFactor> resolved, int order) {
            return new SeedPlan(id, name, enabled, rate, waitDays, deductible, amountMin, amountMax,
                    amountStep, ageMin, ageMax, occupationMax, highRiskOccupation, highRiskAmountCap,
                    order, coverages, periods, resolved);
        }
    }

    record SeedCoverage(String id, String name, String description, String benefitRatio, int sortOrder) {}

    record SeedPeriod(int coveragePeriod, int paymentPeriod, int sortOrder) {}

    record SeedFactor(String dimension, String value, String multiplier) {}

    private CatalogSeedData() {}

    static List<SeedProduct> catalog() {
        return List.of(harbor(), peak(), grove(), breeze(), tide(), pine());
    }

    private static SeedProduct harbor() {
        List<SeedFactor> factors = List.of(
                f("AGE_BAND", "18-25", "0.80"), f("AGE_BAND", "26-30", "1.20"),
                f("AGE_BAND", "31-35", "1.80"), f("AGE_BAND", "36-40", "2.40"),
                f("AGE_BAND", "41-45", "3.00"), f("AGE_BAND", "46-50", "3.80"),
                f("AGE_BAND", "51-55", "4.80"), f("AGE_BAND", "56-60", "6.00"),
                f("GENDER", "MALE", "1.00"), f("GENDER", "FEMALE", "0.95"),
                f("OCCUPATION_CLASS", "1", "1.00"), f("OCCUPATION_CLASS", "2", "1.10"),
                f("OCCUPATION_CLASS", "3", "1.30"), f("OCCUPATION_CLASS", "4", "1.60"),
                f("SOCIAL_INSURANCE", "YES", "1.00"), f("SOCIAL_INSURANCE", "NO", "1.25"),
                f("COVERAGE_PERIOD", "1", "1.00"), f("PAYMENT_PERIOD", "1", "1.00"));
        SeedPlan basic = plan("harbor-basic", "基础版", "0.0010", 30, "1000.00",
                1000, 500000, 1000, 18, 60, 3, 3, 200000,
                List.of(
                        cov("harbor-basic-inpatient", "住院医疗费用报销",
                                "住院医疗费用按约定比例报销，年度限额同保额", "0.80", 1),
                        cov("harbor-basic-outpatient", "门诊手术费用报销",
                                "门诊手术费用按约定比例报销", "0.60", 2)),
                annualPeriods());
        SeedPlan plus = plan("harbor-plus", "尊享版", "0.0014", 30, "0.00",
                1000, 1000000, 1000, 18, 60, 4, 4, 300000,
                List.of(
                        cov("harbor-plus-inpatient", "住院医疗费用报销",
                                "住院医疗费用按约定比例报销，年度限额同保额", "0.90", 1),
                        cov("harbor-plus-outpatient", "门诊手术费用报销",
                                "门诊手术费用按约定比例报销", "0.70", 2),
                        cov("harbor-plus-drugs", "特定药品费用报销",
                                "约定特定药品费用按比例报销", "0.80", 3)),
                annualPeriods());
        return new SeedProduct("harbor", "晴湾住院医疗险", "HEALTH", "harbor", 1,
                resolve(factors, List.of(basic, plus)));
    }

    private static SeedProduct peak() {
        List<SeedFactor> factors = List.of(
                f("AGE_BAND", "18-25", "0.55"), f("AGE_BAND", "26-30", "0.90"),
                f("AGE_BAND", "31-35", "1.20"), f("AGE_BAND", "36-40", "1.60"),
                f("AGE_BAND", "41-45", "2.10"), f("AGE_BAND", "46-50", "2.80"),
                f("AGE_BAND", "51-55", "3.70"),
                f("GENDER", "MALE", "1.00"), f("GENDER", "FEMALE", "0.92"),
                f("OCCUPATION_CLASS", "1", "1.00"), f("OCCUPATION_CLASS", "2", "1.15"),
                f("OCCUPATION_CLASS", "3", "1.35"), f("OCCUPATION_CLASS", "4", "1.65"),
                f("SOCIAL_INSURANCE", "YES", "1.00"), f("SOCIAL_INSURANCE", "NO", "1.15"),
                f("COVERAGE_PERIOD", "10", "1.00"), f("COVERAGE_PERIOD", "20", "1.55"),
                f("COVERAGE_PERIOD", "30", "2.10"),
                f("PAYMENT_PERIOD", "10", "1.00"), f("PAYMENT_PERIOD", "20", "0.85"),
                f("PAYMENT_PERIOD", "30", "0.75"));
        SeedPlan basic = plan("peak-basic", "基础版", "0.0020", 90, "0.00",
                10000, 500000, 10000, 18, 55, 3, 3, 200000,
                List.of(
                        cov("peak-basic-ci", "重大疾病一次性给付",
                                "确诊约定重大疾病后一次性给付保额", "1.00", 1),
                        cov("peak-basic-mild", "轻症疾病一次性给付",
                                "确诊约定轻症疾病后按保额比例给付", "0.30", 2)),
                standardPeriods());
        SeedPlan plus = plan("peak-plus", "尊享版", "0.0024", 90, "0.00",
                20000, 800000, 10000, 18, 55, 4, 4, 300000,
                List.of(
                        cov("peak-plus-ci", "重大疾病一次性给付",
                                "确诊约定重大疾病后一次性给付保额", "1.00", 1),
                        cov("peak-plus-moderate", "中症疾病一次性给付",
                                "确诊约定中症疾病后按保额比例给付", "0.60", 2),
                        cov("peak-plus-mild", "轻症疾病一次性给付",
                                "确诊约定轻症疾病后按保额比例给付", "0.30", 3)),
                standardPeriods());
        return new SeedProduct("peak", "峰岚重大疾病保险", "CRITICAL_ILLNESS", "peak", 2,
                resolve(factors, List.of(basic, plus)));
    }

    private static SeedProduct grove() {
        List<SeedFactor> factors = List.of(
                f("AGE_BAND", "18-25", "0.60"), f("AGE_BAND", "26-30", "0.80"),
                f("AGE_BAND", "31-35", "1.00"), f("AGE_BAND", "36-40", "1.30"),
                f("AGE_BAND", "41-45", "1.80"), f("AGE_BAND", "46-50", "2.50"),
                f("AGE_BAND", "51-55", "3.50"), f("AGE_BAND", "56-60", "4.60"),
                f("GENDER", "MALE", "1.00"), f("GENDER", "FEMALE", "0.78"),
                f("OCCUPATION_CLASS", "1", "1.00"), f("OCCUPATION_CLASS", "2", "1.10"),
                f("OCCUPATION_CLASS", "3", "1.30"), f("OCCUPATION_CLASS", "4", "1.60"),
                f("SOCIAL_INSURANCE", "YES", "1.00"), f("SOCIAL_INSURANCE", "NO", "1.05"),
                f("COVERAGE_PERIOD", "10", "1.00"), f("COVERAGE_PERIOD", "20", "1.65"),
                f("COVERAGE_PERIOD", "30", "2.40"),
                f("PAYMENT_PERIOD", "10", "1.00"), f("PAYMENT_PERIOD", "20", "0.85"),
                f("PAYMENT_PERIOD", "30", "0.75"));
        SeedPlan basic = plan("grove-basic", "基础版", "0.0008", 90, "0.00",
                50000, 1000000, 50000, 18, 60, 3, 3, 300000,
                List.of(
                        cov("grove-basic-death", "身故保险金",
                                "保险期间内身故一次性给付保额", "1.00", 1),
                        cov("grove-basic-disability", "全残保险金",
                                "保险期间内全残一次性给付保额", "1.00", 2)),
                standardPeriods());
        SeedPlan plus = plan("grove-plus", "尊享版", "0.0010", 90, "0.00",
                100000, 2000000, 50000, 18, 60, 4, 4, 500000,
                List.of(
                        cov("grove-plus-death", "身故保险金",
                                "保险期间内身故一次性给付保额", "1.00", 1),
                        cov("grove-plus-disability", "全残保险金",
                                "保险期间内全残一次性给付保额", "1.00", 2),
                        cov("grove-plus-aviation", "航空意外身故额外给付",
                                "航空意外身故在身故保险金外额外给付", "0.50", 3)),
                standardPeriods());
        return new SeedProduct("grove", "青林定期寿险", "LIFE", "grove", 3,
                resolve(factors, List.of(basic, plus)));
    }

    private static SeedProduct breeze() {
        List<SeedFactor> factors = List.of(
                f("AGE_BAND", "18-25", "0.80"), f("AGE_BAND", "26-30", "0.90"),
                f("AGE_BAND", "31-35", "1.00"), f("AGE_BAND", "36-40", "1.10"),
                f("AGE_BAND", "41-45", "1.20"), f("AGE_BAND", "46-50", "1.35"),
                f("AGE_BAND", "51-55", "1.50"), f("AGE_BAND", "56-60", "1.70"),
                f("GENDER", "MALE", "1.00"), f("GENDER", "FEMALE", "0.90"),
                f("OCCUPATION_CLASS", "1", "1.00"), f("OCCUPATION_CLASS", "2", "1.20"),
                f("OCCUPATION_CLASS", "3", "1.50"), f("OCCUPATION_CLASS", "4", "2.00"),
                f("SOCIAL_INSURANCE", "YES", "1.00"), f("SOCIAL_INSURANCE", "NO", "1.05"),
                f("COVERAGE_PERIOD", "1", "1.00"), f("PAYMENT_PERIOD", "1", "1.00"));
        SeedPlan basic = plan("breeze-basic", "基础版", "0.0006", 7, "100.00",
                10000, 500000, 10000, 18, 60, 3, 3, 200000,
                List.of(
                        cov("breeze-basic-death", "意外身故保险金",
                                "意外身故一次性给付保额", "1.00", 1),
                        cov("breeze-basic-disability", "意外伤残保险金",
                                "意外伤残按约定比例给付", "1.00", 2)),
                annualPeriods());
        SeedPlan plus = plan("breeze-plus", "尊享版", "0.0008", 0, "0.00",
                50000, 1000000, 50000, 18, 60, 4, 4, 300000,
                List.of(
                        cov("breeze-plus-death", "意外身故保险金",
                                "意外身故一次性给付保额", "1.00", 1),
                        cov("breeze-plus-disability", "意外伤残保险金",
                                "意外伤残按约定比例给付", "1.00", 2),
                        cov("breeze-plus-medical", "意外医疗费用报销",
                                "意外医疗费用按约定比例报销", "0.30", 3)),
                annualPeriods());
        return new SeedProduct("breeze", "微风意外伤害保险", "ACCIDENT", "breeze", 4,
                resolve(factors, List.of(basic, plus)));
    }

    private static SeedProduct tide() {
        List<SeedFactor> factors = List.of(
                f("AGE_BAND", "18-35", "1.00"), f("AGE_BAND", "36-45", "1.02"),
                f("AGE_BAND", "46-55", "1.05"), f("AGE_BAND", "56-60", "1.08"),
                f("GENDER", "MALE", "1.00"), f("GENDER", "FEMALE", "0.99"),
                f("OCCUPATION_CLASS", "1", "1.00"), f("OCCUPATION_CLASS", "2", "1.01"),
                f("OCCUPATION_CLASS", "3", "1.02"), f("OCCUPATION_CLASS", "4", "1.05"),
                f("SOCIAL_INSURANCE", "YES", "1.00"), f("SOCIAL_INSURANCE", "NO", "1.01"),
                f("COVERAGE_PERIOD", "5", "1.00"), f("PAYMENT_PERIOD", "5", "1.00"));
        SeedPlan standard = plan("tide-standard", "标准版", "0.018", 0, "0.00",
                5000, 100000, 1000, 18, 60, 4, 4, 50000,
                List.of(
                        cov("tide-standard-maturity", "满期生存金",
                                "五年期满按累积现金价值给付", "1.00", 1),
                        cov("tide-standard-death", "身故保障",
                                "保险期间内身故按累积现金价值给付", "1.00", 2)),
                fiveYearPeriods());
        SeedPlan plus = plan("tide-plus", "尊享版", "0.022", 0, "0.00",
                10000, 200000, 1000, 18, 60, 4, 4, 100000,
                List.of(
                        cov("tide-plus-maturity", "满期生存金",
                                "五年期满按累积现金价值给付", "1.00", 1),
                        cov("tide-plus-death", "身故保险金",
                                "保险期间内身故按累积现金价值给付", "1.00", 2),
                        cov("tide-plus-accident", "意外身故额外给付",
                                "意外身故按累积现金价值额外给付", "0.50", 3)),
                fiveYearPeriods());
        return new SeedProduct("tide", "潮汐五年储蓄险", "ANNUITY", "tide", 5,
                resolve(factors, List.of(standard, plus)));
    }

    private static SeedProduct pine() {
        List<SeedFactor> factors = List.of(
                f("AGE_BAND", "18-35", "1.00"), f("AGE_BAND", "36-45", "1.03"),
                f("AGE_BAND", "46-55", "1.06"),
                f("GENDER", "MALE", "1.00"), f("GENDER", "FEMALE", "0.98"),
                f("OCCUPATION_CLASS", "1", "1.00"), f("OCCUPATION_CLASS", "2", "1.01"),
                f("OCCUPATION_CLASS", "3", "1.02"), f("OCCUPATION_CLASS", "4", "1.05"),
                f("SOCIAL_INSURANCE", "YES", "1.00"), f("SOCIAL_INSURANCE", "NO", "1.01"),
                f("COVERAGE_PERIOD", "10", "1.00"), f("COVERAGE_PERIOD", "20", "1.00"),
                f("PAYMENT_PERIOD", "10", "1.00"), f("PAYMENT_PERIOD", "20", "0.90"));
        SeedPlan basic = plan("pine-basic", "基础版", "0.020", 90, "0.00",
                5000, 100000, 1000, 18, 55, 3, 3, 50000,
                List.of(
                        cov("pine-basic-pension", "养老年金给付",
                                "保险期间届满按累积现金价值给付养老年金", "1.00", 1),
                        cov("pine-basic-death", "身故保障",
                                "保险期间内身故按累积现金价值给付", "1.00", 2)),
                List.of(new SeedPeriod(10, 10, 1)));
        SeedPlan plus = plan("pine-plus", "尊享版", "0.024", 90, "0.00",
                10000, 200000, 1000, 18, 55, 4, 4, 100000,
                List.of(
                        cov("pine-plus-pension", "养老年金给付",
                                "保险期间届满按累积现金价值给付养老年金", "1.00", 1),
                        cov("pine-plus-death", "身故保障",
                                "保险期间内身故按累积现金价值给付", "1.00", 2),
                        cov("pine-plus-bonus", "满期祝寿金",
                                "保险期间届满按约定比例额外给付祝寿金", "0.20", 3)),
                List.of(new SeedPeriod(20, 10, 1), new SeedPeriod(20, 20, 2)));
        return new SeedProduct("pine", "松年养老年金保险", "PENSION", "pine", 6,
                resolve(factors, List.of(basic, plus)));
    }

    private static List<SeedPlan> resolve(List<SeedFactor> factors, List<SeedPlan> plans) {
        List<SeedPlan> resolved = new ArrayList<>();
        int order = 1;
        for (SeedPlan plan : plans) resolved.add(plan.withFactors(factorsFor(factors, plan.periods()), order++));
        return List.copyOf(resolved);
    }

    private static List<SeedFactor> factorsFor(List<SeedFactor> factors, List<SeedPeriod> periods) {
        Set<String> coverageValues = new HashSet<>();
        Set<String> paymentValues = new HashSet<>();
        for (SeedPeriod p : periods) {
            coverageValues.add(String.valueOf(p.coveragePeriod()));
            paymentValues.add(String.valueOf(p.paymentPeriod()));
        }
        return factors.stream()
                .filter(f -> !FactorDimensions.COVERAGE_PERIOD.name().equals(f.dimension())
                        || coverageValues.contains(f.value()))
                .filter(f -> !FactorDimensions.PAYMENT_PERIOD.name().equals(f.dimension())
                        || paymentValues.contains(f.value()))
                .toList();
    }

    private static SeedPlan plan(
            String id,
            String name,
            String rate,
            int waitDays,
            String deductible,
            int amountMin,
            int amountMax,
            int amountStep,
            int ageMin,
            int ageMax,
            int occupationMax,
            Integer highRiskOccupation,
            Integer highRiskAmountCap,
            List<SeedCoverage> coverages,
            List<SeedPeriod> periods) {
        return new SeedPlan(id, name, true, rate, waitDays, deductible, amountMin, amountMax, amountStep,
                ageMin, ageMax, occupationMax, highRiskOccupation, highRiskAmountCap, 0,
                coverages, periods, List.of());
    }

    private static SeedCoverage cov(String id, String name, String description, String ratio, int order) {
        return new SeedCoverage(id, name, description, ratio, order);
    }

    private static SeedFactor f(String dimension, String value, String multiplier) {
        return new SeedFactor(dimension, value, multiplier);
    }

    private static List<SeedPeriod> annualPeriods() {
        return List.of(new SeedPeriod(1, 1, 1));
    }

    private static List<SeedPeriod> fiveYearPeriods() {
        return List.of(new SeedPeriod(5, 5, 1));
    }

    private static List<SeedPeriod> standardPeriods() {
        return List.of(
                new SeedPeriod(10, 10, 1), new SeedPeriod(20, 10, 2), new SeedPeriod(20, 20, 3),
                new SeedPeriod(30, 10, 4), new SeedPeriod(30, 20, 5), new SeedPeriod(30, 30, 6));
    }
}
