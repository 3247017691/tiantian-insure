package cn.tiantian.rule;

import java.util.List;

/** 不可变核保结论记录：绑定访客、产品、年龄、职业、住院史、疾病勾选、三态结论与命中规则。 */
public record UnderwritingRecord(
        String underwritingId,
        String visitorId,
        String productId,
        int age,
        int occupationClass,
        boolean admitted,
        List<String> diseases,
        String decision,
        List<String> matchedRules,
        String summary,
        long createdAt,
        long expiresAt) {
    public UnderwritingRecord {
        diseases = diseases == null ? List.of() : List.copyOf(diseases);
        matchedRules = matchedRules == null ? List.of() : List.copyOf(matchedRules);
    }
}
