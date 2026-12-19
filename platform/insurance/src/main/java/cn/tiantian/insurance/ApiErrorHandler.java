package cn.tiantian.insurance;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** 统一错误响应，保证 4xx 返回清晰的 code/message 原因。 */
@RestControllerAdvice
class ApiErrorHandler {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> status(ResponseStatusException exception) {
        int status = exception.getStatusCode().value();
        String code = exception instanceof ApiException api
                ? api.errorCode().code()
                : codeFor(status);
        String message = exception.getReason();
        if (message == null || message.isBlank()) {
            message = exception instanceof ApiException api
                    ? api.errorCode().defaultMessage()
                    : HttpStatus.resolve(status) == null ? "请求失败" : HttpStatus.resolve(status).getReasonPhrase();
        }
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MissingRequestHeaderException.class,
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class
    })
    ResponseEntity<Map<String, String>> badRequest(Exception exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("code", ErrorCode.BAD_REQUEST.code(), "message", "请求参数格式不正确"));
    }

    private static String codeFor(int status) {
        for (ErrorCode code : ErrorCode.values()) {
            if (code.status() == status) return code.code();
        }
        return "ERROR";
    }
}
