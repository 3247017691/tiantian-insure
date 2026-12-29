package cn.tiantian.common.domain;

import java.util.Optional;

/** 险种分类及其计费大类，是策略路由与目录校验的唯一来源。 */
public enum ProductKind {
    HEALTH("医疗险", "PROTECTION"),
    CRITICAL_ILLNESS("重疾险", "PROTECTION"),
    LIFE("定期寿险", "PROTECTION"),
    ACCIDENT("意外险", "PROTECTION"),
    ANNUITY("储蓄年金", "SAVINGS"),
    PENSION("养老年金", "SAVINGS");

    public static final String CATEGORY_PROTECTION = "PROTECTION";
    public static final String CATEGORY_SAVINGS = "SAVINGS";

    private final String label;
    private final String category;

    ProductKind(String label, String category) {
        this.label = label;
        this.category = category;
    }

    public String label() {
        return label;
    }

    public String category() {
        return category;
    }

    public static Optional<ProductKind> parse(String value) {
        if (value == null) return Optional.empty();
        for (ProductKind kind : values()) {
            if (kind.name().equals(value)) return Optional.of(kind);
        }
        return Optional.empty();
    }

    public static String categoryOf(String value) {
        return parse(value).map(ProductKind::category).orElse(null);
    }
}
