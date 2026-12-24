package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.springboot3.config.HazelcastToolkitAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class Boot3MultiClusterSelectionTest {
    private final ApplicationContextRunner starter = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class,
                    HazelcastToolkitAutoConfiguration.class));

    @Test
    void noApplicationInstanceCreatesOneMember() {
        starter.withPropertyValues("hazelcast.toolkit.instance.mode=member",
                "hazelcast.toolkit.cluster-name=selection-" + java.util.UUID.randomUUID(),
                "hazelcast.toolkit.member.network.port=0",
                "hazelcast.toolkit.member.network.join.auto-detection-enabled=false",
                "hazelcast.toolkit.member.network.join.multicast-enabled=false")
                .run(context -> assertThat(context).hasSingleBean(HazelcastInstance.class)
                        .hasBean("hazelcastMemberInstance").hasSingleBean(HzListenersAutoRegistrar.class));
    }

    @Test
    void suppliedInstanceBacksOffAndFeedsTheRegistrar() {
        var orders = mock(HazelcastInstance.class);
        starter.withBean("orders", HazelcastInstance.class, () -> orders).run(context -> {
            assertThat(context).doesNotHaveBean("hazelcastInstance").hasSingleBean(HazelcastInstance.class);
            assertThat(context.getBean(HzListenersAutoRegistrar.class))
                    .extracting("hazelcastInstance").isSameAs(orders);
        });
    }

    @ParameterizedTest
    @CsvSource({"orders,catalog", "catalog,orders", "hazelcastInstance,catalog", "catalog,hazelcastInstance"})
    void stockRegistrarDependsOnTheInjectionPointName(String first, String second) {
        starter.withBean(first, HazelcastInstance.class, () -> mock(HazelcastInstance.class))
                .withBean(second, HazelcastInstance.class, () -> mock(HazelcastInstance.class))
                .run(context -> {
                    if (first.equals("hazelcastInstance") || second.equals("hazelcastInstance")) {
                        assertThat(context.getBeansOfType(HazelcastInstance.class)).hasSize(2);
                        assertThat(context.getBean(HzListenersAutoRegistrar.class))
                                .extracting("hazelcastInstance").isSameAs(context.getBean("hazelcastInstance"));
                    } else {
                        assertThat(context.getStartupFailure()).hasMessageContaining("hzListenersAutoRegistrar")
                                .hasRootCauseInstanceOf(NoUniqueBeanDefinitionException.class);
                    }
                });
    }
}
