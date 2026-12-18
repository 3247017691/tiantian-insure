package cn.tiantian.common.domain;

import java.math.BigDecimal;

public record QuoteResponse(String name, BigDecimal premium, BigDecimal maturity) {}
