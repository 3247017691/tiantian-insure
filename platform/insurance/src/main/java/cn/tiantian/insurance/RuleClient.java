package cn.tiantian.insurance;

import cn.tiantian.common.client.LoadBalancedBaseUrlResolver;
import cn.tiantian.common.client.RestClientFactory;
import cn.tiantian.common.error.ApiException;
import cn.tiantian.common.error.ErrorCode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 调用核保规则服务内部查询接口，读取不可变核保结论记录。 */
@Component
class RuleClient {
    @JsonIgnoreProperties(ignoreUnknown = true)
    record UnderwritingRecord(
            String underwritingId,
            String visitorId,
            String productId,
            Integer age,
            Integer occupationClass,
            Boolean admitted,
            List<String> diseases,
            String decision,
            List<String> matchedRules,
            String summary,
            Long createdAt,
            Long expiresAt) {}

    private final RestClient rest;
    private final LoadBalancedBaseUrlResolver baseUrls;

    RuleClient(
            @Value("${app.rule.base-url:http://127.0.0.1:8184}") String baseUrl,
            @Value("${app.rule.load-balanced:false}") boolean loadBalanced,
            ObjectProvider<LoadBalancerClient> loadBalancer) {
        this.baseUrls = new LoadBalancedBaseUrlResolver(
                baseUrl, loadBalanced, loadBalancer, "核保规则服务");
        this.rest = RestClientFactory.create(Duration.ofSeconds(3), Duration.ofSeconds(5));
    }

    Optional<UnderwritingRecord> find(String underwritingId) {
        String uri = baseUrls.resolve() + "/internal/underwriting/" + underwritingId;
        try {
            UnderwritingRecord record = rest.get()
                    .uri(URI.create(uri))
                    .retrieve()
                    .body(UnderwritingRecord.class);
            if (record == null
                    || record.underwritingId() == null || record.underwritingId().isBlank()
                    || record.visitorId() == null || record.visitorId().isBlank()
                    || record.productId() == null || record.productId().isBlank()
                    || record.age() == null
                    || record.occupationClass() == null
                    || record.decision() == null || record.decision().isBlank()
                    || record.expiresAt() == null) {
                throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "核保规则服务返回内容不完整");
            }
            return Optional.of(record);
        } catch (HttpClientErrorException.NotFound missing) {
            return Optional.empty();
        } catch (ApiException api) {
            throw api;
        } catch (RestClientResponseException error) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE,
                    "核保规则服务异常: HTTP " + error.getStatusCode().value());
        } catch (ResourceAccessException unreachable) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "无法连接核保规则服务");
        } catch (RestClientException malformed) {
            throw new ApiException(ErrorCode.SERVICE_UNAVAILABLE, "无法读取核保规则服务响应");
        }
    }
}
