package cn.tiantian.insurance;

import cn.tiantian.common.dispatch.LocalOrderDispatcher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("!full")
class LocalInfrastructure {
    @Bean(destroyMethod = "close")
    LocalOrderDispatcher localOrderDispatcher(ObjectProvider<Orders> orders) {
        return new LocalOrderDispatcher(id -> orders.getObject().accept(id));
    }
}
