package cn.tiantian.insurance;

import java.util.concurrent.ConcurrentHashMap;

/** 本地模式使用的进程内产品聚合缓存，无需 Redis。 */
final class InMemoryCatalogCache implements CatalogCache {
    private final ConcurrentHashMap<String, String> values = new ConcurrentHashMap<>();

    @Override
    public String get(String key) {
        return values.get(key);
    }

    @Override
    public void put(String key, String value) {
        values.put(key, value);
    }

    @Override
    public void evictProduct(String productId) {
        values.remove(CatalogCacheKeys.product(productId));
    }

    @Override
    public void evictList() {
        values.remove(CatalogCacheKeys.LIST);
    }
}
