package cn.tiantian.insurance;

import cn.tiantian.common.domain.FactorDetail;
import cn.tiantian.common.domain.QuoteParameters;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** 第 3 步：按六个维度查表并累乘试算因子，输出可解释明细。 */
@Component
class FactorPreprocessor {
    record Result(List<FactorDetail> details, BigDecimal totalFactor) {}

    private final CatalogRepository catalog;

    FactorPreprocessor(CatalogRepository catalog) {
        this.catalog = catalog;
    }

    Result preprocess(PlanRecord plan, QuoteParameters params) {
        List<FactorRecord> table = catalog.listFactors(plan.id());
        if (table.isEmpty()) throw bad("保障方案未配置试算因子");

        List<FactorDetail> details = new ArrayList<>();
        BigDecimal total = BigDecimal.ONE;
        for (FactorDimensions dimension : FactorDimensions.values()) {
            String lookup = lookupValue(dimension, params);
            FactorRecord matched = match(table, dimension, lookup, params.age());
            if (matched == null) {
                throw bad("缺少试算因子: " + dimension.label() + " " + lookup);
            }
            details.add(new FactorDetail(
                    dimension.name(),
                    dimension.label(),
                    matched.value(),
                    FactorDimensions.labelOf(dimension.name(), matched.value()),
                    matched.multiplier()));
            total = total.multiply(matched.multiplier());
        }
        return new Result(List.copyOf(details), total.setScale(6, RoundingMode.HALF_UP));
    }

    private static String lookupValue(FactorDimensions dimension, QuoteParameters params) {
        return switch (dimension) {
            case AGE_BAND -> String.valueOf(params.age());
            case GENDER -> params.gender();
            case OCCUPATION_CLASS -> String.valueOf(params.occupationClass());
            case SOCIAL_INSURANCE -> params.socialInsurance() ? "YES" : "NO";
            case COVERAGE_PERIOD -> String.valueOf(params.coveragePeriod());
            case PAYMENT_PERIOD -> String.valueOf(params.paymentPeriod());
        };
    }

    private static FactorRecord match(List<FactorRecord> table, FactorDimensions dimension,
                                      String lookup, int age) {
        for (FactorRecord factor : table) {
            if (!dimension.name().equals(factor.dimension())) continue;
            if (dimension == FactorDimensions.AGE_BAND) {
                if (ageInBand(age, factor.value())) return factor;
            } else if (factor.value().equals(lookup)) {
                return factor;
            }
        }
        return null;
    }

    private static boolean ageInBand(int age, String band) {
        String[] parts = band.split("-");
        if (parts.length != 2) return false;
        try {
            int low = Integer.parseInt(parts[0]);
            int high = Integer.parseInt(parts[1]);
            return age >= low && age <= high;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private static ApiException bad(String message) {
        return new ApiException(ErrorCode.BAD_REQUEST, message);
    }
}
