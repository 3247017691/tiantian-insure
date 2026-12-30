package cn.tiantian.insurance;

import cn.tiantian.common.api.RequestHeaders;
import cn.tiantian.common.error.ApiException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 在请求体解析前拦截未授权的运营接口，统一返回 403。 */
@Component
class AdminAuthFilter extends OncePerRequestFilter {
    private final AdminGuard guard;

    AdminAuthFilter(AdminGuard guard) {
        this.guard = guard;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean adminPath = path.startsWith("/api/admin/")
                || (path.equals("/api/products") && "PUT".equalsIgnoreCase(request.getMethod()));
        if (!adminPath) {
            chain.doFilter(request, response);
            return;
        }
        try {
            guard.require(request.getHeader(RequestHeaders.X_ADMIN));
        } catch (ApiException forbidden) {
            response.setStatus(forbidden.getStatusCode().value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"code\":\"FORBIDDEN\",\"message\":\"管理令牌无效\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
