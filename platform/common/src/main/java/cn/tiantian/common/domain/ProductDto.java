package cn.tiantian.common.domain;

import java.math.BigDecimal;

/** 产品列表摘要，保留旧版 id/name/kind/rate/enabled 字段。 */
public record ProductDto(
        String id,
        String name,
        String kind,
        String category,
        BigDecimal rate,
        Boolean enabled,
        Integer planCount) {
    public ProductDto(String id, String name, String kind, BigDecimal rate, Boolean enabled) {
        this(id, name, kind, ProductKind.categoryOf(kind), rate, enabled, null);
    }
}
