package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.spring.test.StartupPropertyDiagnosticsTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StartupPropertyDiagnosticsTest extends StartupPropertyDiagnosticsTestSupport {
    StartupPropertyDiagnosticsTest() {
        super(HazelcastToolkitAutoConfiguration.class);
    }

    @Test
    void generatedDefinitionShapeStillWarnsBeforeItsSupplier() {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("generated-fixture", Map.of(WRONG_MODE, "member")));
        var beans = new DefaultListableBeanFactory();
        beans.registerBeanDefinition("toolkitConfig", new RootBeanDefinition(HazelcastToolkitAutoConfiguration.class));
        var instance = new RootBeanDefinition(HazelcastInstance.class);
        // Generated definitions record the factory bean and supplier, but no factory method name.
        instance.setFactoryBeanName("toolkitConfig");
        var stop = new IllegalStateException("synthetic supplier stop");
        instance.setInstanceSupplier(() -> {
            assertEquals(List.of(MODE_WARNING), warnings());
            throw stop;
        });
        beans.registerBeanDefinition("hazelcastInstance", instance);

        HazelcastToolkitAutoConfiguration.checkMemberMapSettings(environment).postProcessBeanFactory(beans);
        assertEquals(List.of(), warnings());
        var failure = assertThrows(BeanCreationException.class, () -> beans.getBean("hazelcastInstance"));
        assertSame(stop, failure.getMostSpecificCause());
        assertEquals(List.of(MODE_WARNING), warnings());
    }
}
