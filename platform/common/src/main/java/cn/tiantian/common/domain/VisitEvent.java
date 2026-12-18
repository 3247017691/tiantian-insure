package cn.tiantian.common.domain;

import java.util.UUID;

public record VisitEvent(UUID id, String page, boolean member) {}
