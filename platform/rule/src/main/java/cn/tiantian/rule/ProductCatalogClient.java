package cn.tiantian.rule;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 通过保险服务产品目录接口校验产品是否存在且上架，并读取产品名称与核保规则包。 */
@Component
class ProductCatalogClient {
    @JsonIgnoreProperties(ignoreUnknown = true)
    record ProductSummary(String id, String name, Boolean enabled, String underwritingPack) {}

    private final RestClient rest;
    private final String baseUrl;
    private final boolean loadBalanced;
    private final ObjectProvider<LoadBalancerClient> loadBalancer;

    ProductCatalogClient(
            @Value("${app.insurance.base-url}") String baseUrl,
            @Value("${app.insurance.load-balanced}") boolean loadBalanced,
            ObjectProvider<LoadBalancerClient> loadBalancer) {
        this.baseUrl = baseUrl;
        this.loadBalanced = loadBalanced;
        this.loadBalancer = loadBalancer;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(3));
        requestFactory.setReadTimeout(Duration.ofSeconds(5));
        this.rest = RestClient.builder().requestFactory(requestFactory).build();
    }

    ProductSummary requireEnabledProduct(String productId) {
        if (productId == null || productId.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "产品标识不能为空");
        }
        if (!productId.matches("[a-z0-9-]{1,40}")) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "产品标识格式不正确");
        }
        String uri = resolveBaseUrl() + "/api/products/" + productId;
        try {
            ProductSummary product = rest.get()
                    .uri(URI.create(uri))
                    .retrieve()
                    .body(ProductSummary.class);
            if (product == null || product.name() == null || product.name().isBlank()) {
                throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "产品目录返回内容不完整");
            }
            if (!Boolean.TRUE.equals(product.enabled())) {
                throw new ApiException(ErrorCode.NOT_FOUND, "产品不存在或已下架: " + productId);
            }
            if (product.underwritingPack() != null && !product.underwritingPack().equals(productId)) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "产品核保规则包与产品标识不一致: " + productId);
            }
            return product;
        } catch (HttpClientErrorException.NotFound missing) {
            throw new ApiException(ErrorCode.NOT_FOUND, "产品不存在或已下架: " + productId);
        } catch (RestClientResponseException error) {
            throw new ApiException(
                    ErrorCode.SERVICE_UNAVAILABLE,
                    "产品目录服务异常: HTTP " + error.getStatusCode().value());
        } catch (ResourceAccessException unreachable) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "无法连接产品目录服务");
        } catch (RestClientException malformed) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "无法读取产品目录响应");
        }
    }

    private String resolveBaseUrl() {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (!loadBalanced) return trimmed;
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException invalid) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "保险服务地址配置不正确");
        }
        String serviceId = uri.getHost();
        if (serviceId == null || serviceId.isBlank()) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "保险服务地址缺少服务名");
        }
        LoadBalancerClient client = loadBalancer.getIfAvailable();
        if (client == null) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "未启用负载均衡客户端");
        }
        ServiceInstance instance = client.choose(serviceId);
        if (instance == null) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "无法解析保险服务实例: " + serviceId);
        }
        String base = (instance.isSecure() ? "https://" : "http://")
                + instance.getHost() + ":" + instance.getPort();
        String path = uri.getRawPath();
        return path == null || path.isEmpty() || "/".equals(path) ? base : base + path;
    }
}
