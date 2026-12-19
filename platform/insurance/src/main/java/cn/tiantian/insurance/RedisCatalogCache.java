package cn.tiantian.insurance;

import org.springframework.data.redis.core.StringRedisTemplate;

/** 全栈模式使用的 Redis 产品聚合缓存，连接通过 spring.data.redis.* 配置。 */
final class RedisCatalogCache implements CatalogCache {
    private final StringRedisTemplate redis;

    RedisCatalogCache(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public String get(String key) {
        return redis.opsForValue().get(key);
    }

    @Override
    public void put(String key, String value) {
        redis.opsForValue().set(key, value);
    }

    @Override
    public void evictProduct(String productId) {
        redis.delete(CatalogCacheKeys.product(productId));
    }

    @Override
    public void evictList() {
        redis.delete(CatalogCacheKeys.LIST);
    }
}
