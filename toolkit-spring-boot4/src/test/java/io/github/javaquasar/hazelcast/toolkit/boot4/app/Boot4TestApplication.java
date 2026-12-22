package io.github.javaquasar.hazelcast.toolkit.boot4.app;

import io.github.javaquasar.hazelcast.toolkit.spring.test.l2.SharedTestCachedEntity;
import io.github.javaquasar.hazelcast.toolkit.spring.test.l2.SharedTestCachedEntityRepository;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication
@EntityScan(basePackageClasses = SharedTestCachedEntity.class)
@EnableJpaRepositories(basePackageClasses = SharedTestCachedEntityRepository.class)
public class Boot4TestApplication {
}
