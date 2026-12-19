package cn.tiantian.insurance;

/** 产品聚合详情与列表的派生读缓存抽象；本地内存与全栈 Redis 实现同一契约。 */
interface CatalogCache {
    String get(String key);

    void put(String key, String value);

    void evictProduct(String productId);

    void evictList();
}

final class CatalogCacheKeys {
    static final String LIST = "tti:catalog:products";
    static final String PRODUCT_PREFIX = "tti:catalog:product:";

    private CatalogCacheKeys() {}

    static String product(String id) {
        return PRODUCT_PREFIX + id;
    }
}
