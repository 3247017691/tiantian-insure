package cn.tiantian.common.domain;

import java.util.Optional;

/** 核保结论三态；JSON、数据库与 MCP 契约均使用枚举名作为字符串。 */
public enum UnderwritingDecision {
    APPROVED,
    MANUAL_REVIEW,
    DECLINED;

    public static Optional<UnderwritingDecision> parse(String value) {
        if (value == null) return Optional.empty();
        for (UnderwritingDecision decision : values()) {
            if (decision.name().equals(value)) return Optional.of(decision);
        }
        return Optional.empty();
    }
}
