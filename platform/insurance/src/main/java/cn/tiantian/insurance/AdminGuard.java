package cn.tiantian.insurance;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 校验 X-Admin 是否等于配置的 ADMIN_TOKEN；未配置或缺失时一律 403。 */
@Component
class AdminGuard {
    private final byte[] token;

    AdminGuard(@Value("${app.admin:}") String admin) {
        this.token = admin == null ? new byte[0] : admin.getBytes(StandardCharsets.UTF_8);
    }

    void require(String key) {
        if (token.length == 0 || key == null
                || !MessageDigest.isEqual(token, key.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(ErrorCode.FORBIDDEN, "管理令牌无效");
        }
    }
}
