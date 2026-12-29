package cn.tiantian.common.client;

import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;

import static org.junit.jupiter.api.Assertions.*;

class LoadBalancedBaseUrlResolverTest {
    @Test
    void returnsTrimmedDirectBaseUrlWithoutLoadBalancerLookup() {
        LoadBalancerClient client = clientFor(null);
        var resolver = new LoadBalancedBaseUrlResolver(
                "http://127.0.0.1:8184/", false, provider(client), "核保规则服务");

        assertEquals("http://127.0.0.1:8184", resolver.resolve());
    }

    @Test
    void resolvesServiceInstanceAndPreservesBasePath() {
        ServiceInstance instance =
                new DefaultServiceInstance("rule-1", "tiantian-rule", "10.0.0.2", 8184, false);
        var resolver = new LoadBalancedBaseUrlResolver(
                "http://tiantian-rule:8686/rule", true, provider(clientFor(instance)), "核保规则服务");

        assertEquals("http://10.0.0.2:8184/rule", resolver.resolve());
    }

    @Test
    void resolvesSecureServiceInstanceWithoutPath() {
        ServiceInstance instance =
                new DefaultServiceInstance("insurance-1", "tiantian-insurance", "10.0.0.3", 8443, true);
        var resolver = new LoadBalancedBaseUrlResolver(
                "http://tiantian-insurance", true, provider(clientFor(instance)), "保险服务");

        assertEquals("https://10.0.0.3:8443", resolver.resolve());
    }

    @Test
    void reportsServiceSpecificConfigurationErrors() {
        var invalid = new LoadBalancedBaseUrlResolver(
                "http://bad host", true, provider(clientFor(null)), "保险服务");
        ApiException invalidError = assertThrows(ApiException.class, invalid::resolve);
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, invalidError.errorCode());
        assertTrue(invalidError.getMessage().contains("保险服务地址配置不正确"));

        var missingService = new LoadBalancedBaseUrlResolver(
                "/relative", true, provider(clientFor(null)), "核保规则服务");
        ApiException missingError = assertThrows(ApiException.class, missingService::resolve);
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, missingError.errorCode());
        assertTrue(missingError.getMessage().contains("核保规则服务地址缺少服务名"));

        var noClient = new LoadBalancedBaseUrlResolver(
                "http://tiantian-rule", true, provider(null), "核保规则服务");
        ApiException noClientError = assertThrows(ApiException.class, noClient::resolve);
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, noClientError.errorCode());
        assertEquals("未启用负载均衡客户端", noClientError.getReason());

        var noInstance = new LoadBalancedBaseUrlResolver(
                "http://tiantian-insurance", true, provider(clientFor(null)), "保险服务");
        ApiException noInstanceError = assertThrows(ApiException.class, noInstance::resolve);
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, noInstanceError.errorCode());
        assertTrue(noInstanceError.getMessage().contains("无法解析保险服务实例: tiantian-insurance"));
    }

    private static ObjectProvider<LoadBalancerClient> provider(LoadBalancerClient client) {
        return new ObjectProvider<>() {
            @Override
            public LoadBalancerClient getObject() {
                return client;
            }

            @Override
            public LoadBalancerClient getObject(Object... args) {
                return client;
            }

            @Override
            public LoadBalancerClient getIfAvailable() {
                return client;
            }
        };
    }

    private static LoadBalancerClient clientFor(ServiceInstance instance) {
        return (LoadBalancerClient) Proxy.newProxyInstance(
                LoadBalancerClient.class.getClassLoader(),
                new Class<?>[] {LoadBalancerClient.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "choose" -> instance;
                    case "toString" -> "FakeLoadBalancerClient";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
