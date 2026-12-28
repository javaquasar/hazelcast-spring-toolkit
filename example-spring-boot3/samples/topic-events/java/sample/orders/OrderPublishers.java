package sample.orders;

import com.hazelcast.core.HazelcastInstance;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class OrderPublishers {
    @Bean
    OrderEventPublisher orderPublisher(@Qualifier("ordersClient") HazelcastInstance client) {
        return OrderEventPublisher.ordinary(() -> client);
    }

    @Bean
    OrderEventPublisher reliableOrderPublisher(@Qualifier("ordersClient") HazelcastInstance client) {
        return OrderEventPublisher.reliable(() -> client);
    }

    @Bean
    OrderService orders(@Qualifier("orderPublisher") OrderEventPublisher publisher) {
        return new OrderService(publisher);
    }

    @Bean
    OrderService reliableOrders(@Qualifier("reliableOrderPublisher") OrderEventPublisher publisher) {
        return new OrderService(publisher);
    }
}
