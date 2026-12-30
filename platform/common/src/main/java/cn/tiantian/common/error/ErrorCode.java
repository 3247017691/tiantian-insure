package cn.tiantian.common.error;

/** 对外错误模型：HTTP 状态码保持与旧版接口一致。 */
public enum ErrorCode {
    BAD_REQUEST(400, "BAD_REQUEST", "请检查请求参数"),
    FORBIDDEN(403, "FORBIDDEN", "无权访问"),
    NOT_FOUND(404, "NOT_FOUND", "资源不存在"),
    CONFLICT(409, "CONFLICT", "请求冲突"),
    UNPROCESSABLE_ENTITY(422, "UNPROCESSABLE_ENTITY", "请求无法处理"),
    TOO_MANY_REQUESTS(429, "TOO_MANY_REQUESTS", "请求过于频繁"),
    SERVICE_UNAVAILABLE(503, "SERVICE_UNAVAILABLE", "服务暂不可用");

    private final int status;
    private final String code;
    private final String defaultMessage;

    ErrorCode(int status, String code, String defaultMessage) {
        this.status = status;
        this.code = code;
        this.defaultMessage = defaultMessage;
    }

    public int status() { return status; }
    public String code() { return code; }
    public String defaultMessage() { return defaultMessage; }
}
