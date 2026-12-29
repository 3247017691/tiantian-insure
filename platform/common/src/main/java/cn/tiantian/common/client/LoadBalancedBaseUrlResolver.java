package cn.tiantian.common.client;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.net.URI;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;

/** 解析直连基址，或在启用负载均衡时通过 Spring Cloud LoadBalancer 选择服务实例。 */
public final class LoadBalancedBaseUrlResolver {
    private final String baseUrl;
    private final boolean loadBalanced;
    private final ObjectProvider<LoadBalancerClient> loadBalancer;
    private final String serviceLabel;

    public LoadBalancedBaseUrlResolver(
            String baseUrl,
            boolean loadBalanced,
            ObjectProvider<LoadBalancerClient> loadBalancer,
            String serviceLabel) {
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
        this.loadBalanced = loadBalanced;
        this.loadBalancer = Objects.requireNonNull(loadBalancer, "loadBalancer");
        this.serviceLabel = Objects.requireNonNull(serviceLabel, "serviceLabel");
    }

    public String resolve() {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (!loadBalanced) return trimmed;
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException invalid) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, serviceLabel + "地址配置不正确");
        }
        String serviceId = uri.getHost();
        if (serviceId == null || serviceId.isBlank()) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, serviceLabel + "地址缺少服务名");
        }
        LoadBalancerClient client = loadBalancer.getIfAvailable();
        if (client == null) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "未启用负载均衡客户端");
        }
        ServiceInstance instance = client.choose(serviceId);
        if (instance == null) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE,
                    "无法解析" + serviceLabel + "实例: " + serviceId);
        }
        String base = (instance.isSecure() ? "https://" : "http://")
                + instance.getHost() + ":" + instance.getPort();
        String path = uri.getRawPath();
        return path == null || path.isEmpty() || "/".equals(path) ? base : base + path;
    }
}
