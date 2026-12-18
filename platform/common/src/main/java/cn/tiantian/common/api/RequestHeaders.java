package cn.tiantian.common.api;

/** 网关与业务服务之间统一透传的请求头。 */
public final class RequestHeaders {
    public static final String X_VISITOR = "X-Visitor";
    public static final String X_ADMIN = "X-Admin";
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private RequestHeaders() {}
}
