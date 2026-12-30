package cn.tiantian.common.error;

import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

/** 业务服务统一抛出的领域异常，保留 ResponseStatusException 的 HTTP 语义。 */
public class ApiException extends ResponseStatusException {
    private final ErrorCode errorCode;

    public ApiException(ErrorCode errorCode) {
        this(errorCode, null);
    }

    public ApiException(ErrorCode errorCode, String reason) {
        super(HttpStatusCode.valueOf(errorCode.status()),
                reason == null || reason.isBlank() ? errorCode.defaultMessage() : reason);
        this.errorCode = errorCode;
    }

    public ErrorCode errorCode() {
        return errorCode;
    }
}
