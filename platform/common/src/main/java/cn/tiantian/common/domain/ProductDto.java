package cn.tiantian.common.domain;

import java.math.BigDecimal;

public record ProductDto(String id, String name, String kind, BigDecimal rate, Boolean enabled) {}
