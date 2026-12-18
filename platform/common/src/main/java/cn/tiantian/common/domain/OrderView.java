package cn.tiantian.common.domain;

import java.math.BigDecimal;

public record OrderView(
        String id, String title, String state, BigDecimal premium, long expires, String policy) {}
