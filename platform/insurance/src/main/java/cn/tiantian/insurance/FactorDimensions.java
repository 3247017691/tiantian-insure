package cn.tiantian.insurance;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Optional;

/** 试算因子维度定义、校验与可读标签。 */
enum FactorDimensions {
    AGE_BAND("年龄段"),
    GENDER("性别"),
    OCCUPATION_CLASS("职业等级"),
    SOCIAL_INSURANCE("社保状态"),
    COVERAGE_PERIOD("保障期间"),
    PAYMENT_PERIOD("缴费期间");

    private final String label;

    FactorDimensions(String label) {
        this.label = label;
    }

    String label() {
        return label;
    }

    static Optional<FactorDimensions> parse(String value) {
        if (value == null) return Optional.empty();
        return Arrays.stream(values()).filter(d -> d.name().equals(value)).findFirst();
    }

    static String labelOf(String dimension, String value) {
        FactorDimensions parsed = parse(dimension).orElse(null);
        if (parsed == null) return value;
        return switch (parsed) {
            case AGE_BAND -> value + " 岁";
            case GENDER -> "MALE".equals(value) ? "男" : "FEMALE".equals(value) ? "女" : value;
            case OCCUPATION_CLASS -> value + " 类";
            case SOCIAL_INSURANCE -> "YES".equals(value) ? "有社保" : "NO".equals(value) ? "无社保" : value;
            case COVERAGE_PERIOD -> "保 " + value + " 年";
            case PAYMENT_PERIOD -> "缴 " + value + " 年";
        };
    }

    /** 校验运营提交的因子维度与取值，非法配置以 HTTP 400 拒绝。 */
    static void requireValid(String dimension, String value) {
        FactorDimensions parsed = parse(dimension)
                .orElseThrow(() -> bad("未知的试算因子维度: " + dimension));
        if (value == null || value.isBlank() || value.length() > 32) {
            throw bad("试算因子取值不能为空");
        }
        switch (parsed) {
            case AGE_BAND -> {
                if (!value.matches("\\d{1,3}-\\d{1,3}")) throw bad("年龄段格式应为 18-25");
                String[] parts = value.split("-");
                int low = Integer.parseInt(parts[0]);
                int high = Integer.parseInt(parts[1]);
                if (low > high || low < 0 || high > 120) throw bad("年龄段范围不合法: " + value);
            }
            case GENDER -> {
                if (!value.equals("MALE") && !value.equals("FEMALE")) throw bad("性别取值只能是 MALE 或 FEMALE");
            }
            case OCCUPATION_CLASS -> {
                if (!value.matches("[1-4]")) throw bad("职业等级取值只能是 1 到 4");
            }
            case SOCIAL_INSURANCE -> {
                if (!value.equals("YES") && !value.equals("NO")) throw bad("社保状态取值只能是 YES 或 NO");
            }
            case COVERAGE_PERIOD, PAYMENT_PERIOD -> {
                if (!value.matches("[1-9]\\d?") || Integer.parseInt(value) > 60) {
                    throw bad("期间取值应为 1 到 60 的整数年");
                }
            }
        }
    }

    static Comparator<FactorRecord> comparator() {
        return Comparator.comparingInt((FactorRecord f) -> parse(f.dimension()).map(Enum::ordinal).orElse(99))
                .thenComparing(FactorRecord::value, FactorDimensions::compareValues);
    }

    private static int compareValues(String a, String b) {
        if (a.matches("\\d+") && b.matches("\\d+")) {
            return Integer.compare(Integer.parseInt(a), Integer.parseInt(b));
        }
        String[] ab = a.split("-");
        String[] bb = b.split("-");
        if (ab.length == 2 && bb.length == 2
                && ab[0].matches("\\d+") && bb[0].matches("\\d+")) {
            int low = Integer.compare(Integer.parseInt(ab[0]), Integer.parseInt(bb[0]));
            if (low != 0) return low;
            return Integer.compare(Integer.parseInt(ab[1]), Integer.parseInt(bb[1]));
        }
        if (GENDER.name().equals(a) || GENDER.name().equals(b)) {
            return Boolean.compare(!"MALE".equals(a), !"MALE".equals(b));
        }
        if (SOCIAL_INSURANCE.name().equals(a) || SOCIAL_INSURANCE.name().equals(b)) {
            return Boolean.compare(!"YES".equals(a), !"YES".equals(b));
        }
        return a.compareTo(b);
    }

    private static ApiException bad(String message) {
        return new ApiException(ErrorCode.BAD_REQUEST, message);
    }
}
