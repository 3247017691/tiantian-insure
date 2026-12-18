package cn.tiantian.insurance;

import cn.tiantian.common.lock.LocalLockProvider;
import cn.tiantian.common.lock.LockProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class LockConfiguration {
    @Bean
    LockProvider lockProvider() {
        return new LocalLockProvider();
    }
}
