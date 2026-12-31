package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HzToolkitMetricsController;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

import javax.cache.CacheManager;

@Configuration(proxyBeanMethods = false)
@AutoConfigureAfter({HazelcastToolkitAutoConfiguration.class, HazelcastJCacheAutoConfiguration.class})
@Conditional(HazelcastToolkitWithoutJCacheAutoConfiguration.NotExcluded.class)
@ConditionalOnClass({HzToolkitMetricsController.class, CacheManager.class})
@ConditionalOnBean({HazelcastInstance.class, CacheManager.class})
@ConditionalOnProperty(prefix = "hazelcast.toolkit.metrics.diagnostic-endpoint", name = "enabled", havingValue = "true")
class HazelcastDiagnosticsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    HzToolkitMetricsController hzToolkitMetricsController(CacheManager cacheManager, HazelcastInstance instance) {
        return new HzToolkitMetricsController(cacheManager, instance);
    }
}
