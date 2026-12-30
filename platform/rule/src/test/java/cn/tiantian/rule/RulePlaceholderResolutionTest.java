package cn.tiantian.rule;

import com.alibaba.cloud.nacos.NacosDiscoveryProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

/** URule 引入的占位符解析器不能吞掉 ${spring.application.name:} 默认值，否则 Nacos 注册服务名为空。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.cloud.nacos.discovery.enabled=true",
            "spring.cloud.nacos.discovery.register-enabled=false",
            "spring.cloud.nacos.discovery.fail-fast=false",
            "spring.cloud.nacos.discovery.server-addr=127.0.0.1:18848",
            "spring.cloud.nacos.discovery.ip=127.0.0.1"
        })
class RulePlaceholderResolutionTest {
    @Autowired NacosDiscoveryProperties nacosDiscoveryProperties;
    @Value("${app.underwriting.ttl}") long ttl;

    @Test
    void nacosServiceNameAndAppPropertiesResolveWithUruleContextLoaded() {
        assertEquals("tiantian-rule", nacosDiscoveryProperties.getService());
        assertEquals(1800, ttl);
    }
}
