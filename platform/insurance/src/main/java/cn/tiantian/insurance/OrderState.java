package cn.tiantian.insurance;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** 投保单状态码单一来源；数据库与 JSON 仍输出大写状态码字符串。 */
enum OrderState {
    QUEUED,
    PENDING,
    UNDERWRITING_REVIEW,
    ISSUED,
    CLOSED;

    static final Set<String> CODES = Arrays.stream(values())
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    static boolean isValid(String code) {
        return code != null && CODES.contains(code);
    }
}
