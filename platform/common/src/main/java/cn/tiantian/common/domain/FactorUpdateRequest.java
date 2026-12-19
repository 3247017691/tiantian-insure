package cn.tiantian.common.domain;

import java.math.BigDecimal;

public record FactorUpdateRequest(String dimension, String value, BigDecimal multiplier) {}
