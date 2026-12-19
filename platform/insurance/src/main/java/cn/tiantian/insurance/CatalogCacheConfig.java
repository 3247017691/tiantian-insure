package cn.tiantian.insurance;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
class CatalogCacheConfig {
    @Bean
    @Profile("!full")
    CatalogCache inMemoryCatalogCache() {
        return new InMemoryCatalogCache();
    }

    @Bean
    @Profile("full")
    CatalogCache redisCatalogCache(StringRedisTemplate redis) {
        return new RedisCatalogCache(redis);
    }
}
