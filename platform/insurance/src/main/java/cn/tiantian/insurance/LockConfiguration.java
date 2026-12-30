package cn.tiantian.insurance;

import cn.tiantian.common.lock.LocalLockProvider;
import cn.tiantian.common.lock.LockProvider;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
class LockConfiguration {
    @Bean
    @Profile("!full")
    LockProvider lockProvider() {
        return new LocalLockProvider();
    }

    @Bean(destroyMethod = "shutdown")
    @Profile("full")
    RedissonClient redissonClient(
            @Value("${spring.data.redis.host:127.0.0.1}") String host,
            @Value("${spring.data.redis.port:26379}") int port,
            @Value("${spring.data.redis.password:}") String password) {
        Config config = new Config();
        var server = config.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                .setDatabase(0)
                .setConnectTimeout(5000)
                .setTimeout(3000);
        if (password != null && !password.isBlank()) {
            server.setPassword(password);
        }
        return Redisson.create(config);
    }

    @Bean
    @Profile("full")
    LockProvider redissonLockProvider(
            RedissonClient redisson,
            @Value("${app.lock.wait-ms:5000}") long waitMs,
            @Value("${app.lock.lease-ms:15000}") long leaseMs) {
        return new RedissonLockProvider(redisson, waitMs, leaseMs);
    }
}
