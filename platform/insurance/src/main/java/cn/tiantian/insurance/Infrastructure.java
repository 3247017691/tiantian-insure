package cn.tiantian.insurance;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("full")
class Infrastructure {
    @Bean
    XxlJobSpringExecutor executor(
            @Value("${STACK_PASSWORD}") String token,
            @Value("${REGISTER_IP:127.0.0.1}") String ip) {
        var executor = new XxlJobSpringExecutor();
        executor.setAppname("tiantian");
        executor.setAdminAddresses("http://127.0.0.1:18080/xxl-job-admin");
        executor.setAccessToken(token);
        executor.setIp(ip);
        executor.setPort(19999);
        executor.setLogPath(".runtime/xxl");
        return executor;
    }
}
