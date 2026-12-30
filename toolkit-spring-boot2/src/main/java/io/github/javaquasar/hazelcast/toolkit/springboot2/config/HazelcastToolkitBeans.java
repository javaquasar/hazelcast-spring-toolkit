package io.github.javaquasar.hazelcast.toolkit.springboot2.config;

import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.spi.properties.ClusterProperty;
import com.hazelcast.spring.context.SpringManagedContext;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberFactory;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compact.CompactClientConfigSupport;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientNameSettings;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastConnectionSettingsResolver;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HazelcastClientProperties;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.compact.SpringCompactSerializerResolver;
import io.github.javaquasar.hazelcast.toolkit.spring.config.MemberMapConfiguration;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;

import java.util.List;

/** Core bean definitions shared by the two mutually exclusive starter entries. */
abstract class HazelcastToolkitBeans {

    private static final String HAZELCAST_LOGGING_TYPE = "hazelcast.logging.type";

    @Bean
    static BeanFactoryPostProcessor checkMemberMapSettings(Environment environment) {
        return MemberMapConfiguration.check(environment, HazelcastToolkitBeans.class, false);
    }

    @Bean
    @ConditionalOnMissingBean
    public ClassScanner classScanner() {
        return new ReflectionsClassScanner();
    }

    /** Retained for direct callers of the original factory method. */
    public HazelcastClientFactory hazelcastClientFactory(ClassScanner scanner,
                                                         HzToolkitProperties properties,
                                                         ObjectProvider<HazelcastClientConfigCustomizer> customizers) {
        return new HazelcastClientFactory(scanner, properties, customizers.orderedStream().toList());
    }

    @Bean("hazelcastClientFactory")
    @ConditionalOnMissingBean
    HazelcastClientFactory managedClientFactory(ClassScanner scanner, HzToolkitProperties properties,
                                                ListableBeanFactory beans,
                                                ObjectProvider<HazelcastClientConfigCustomizer> customizers) {
        return new HazelcastClientFactory(scanner, properties, customizers.orderedStream().toList(),
                new SpringCompactSerializerResolver(beans));
    }

    /** Retained for direct callers of the original factory method. */
    public HazelcastMemberFactory hazelcastMemberFactory(ClassScanner scanner,
                                                         ObjectProvider<HazelcastMemberConfigCustomizer> customizers) {
        return new HazelcastMemberFactory(scanner, customizers.orderedStream().toList());
    }

    @Bean("hazelcastMemberFactory")
    @ConditionalOnMissingBean
    HazelcastMemberFactory managedMemberFactory(ClassScanner scanner, HzToolkitProperties properties,
                                                ListableBeanFactory beans,
                                                ObjectProvider<HazelcastMemberConfigCustomizer> customizers) {
        var compact = new CompactClientConfigSupport(scanner, properties.getCompact().getBasePackages(),
                new SpringCompactSerializerResolver(beans));
        var ordered = customizers.orderedStream().toList();
        var maps = properties.getMember().getMaps();
        if (!maps.isEmpty()) {
            return HazelcastMemberFactory.withMaps(compact, ordered, maps);
        }
        // Spring will shut down this bean. Unlike direct factory callers it must never adopt a named member.
        return new HazelcastMemberFactory(compact, ordered) {
            @Override
            public HazelcastInstance createMember(String name, String cluster, boolean lite, int port,
                                                  boolean increment, String address, boolean autoDetection,
                                                  boolean multicast, List<String> seeds, String basePackage) {
                return Hazelcast.newHazelcastInstance(createMemberConfig(name, cluster, lite, port, increment,
                        address, autoDetection, multicast, seeds, basePackage));
            }
        };
    }

    @Bean
    public HazelcastClientConfigCustomizer hazelcastEnterpriseLicenseKeyCustomizer(
            HazelcastClientProperties props,
            HzToolkitProperties toolkitProps) {
        return clientConfig -> {
            String licenseKey = HazelcastConnectionSettingsResolver.enterpriseLicenseKey(toolkitProps, props);
            if (licenseKey != null && !licenseKey.isBlank()) {
                clientConfig.setProperty(ClusterProperty.ENTERPRISE_LICENSE_KEY.getName(), licenseKey);
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(HazelcastInstance.class)
    @ConditionalOnProperty(prefix = "hazelcast.toolkit.instance", name = "mode", havingValue = "client", matchIfMissing = true)
    public HazelcastInstance hazelcastInstance(HazelcastClientFactory factory,
                                               HazelcastClientProperties props,
                                               HzToolkitProperties toolkitProps,
                                               Environment environment) {
        HazelcastClientNameSettings names = HazelcastClientNameSettings.resolve(toolkitProps, props);
        return factory.createClient(
                names.baseName(),
                names.explicitInstanceName(),
                environment.getProperty("spring.application.name"),
                HazelcastConnectionSettingsResolver.clusterName(
                        toolkitProps, props, HzToolkitProperties.Instance.Mode.CLIENT),
                HazelcastConnectionSettingsResolver.seedMembers(
                        toolkitProps, props, HzToolkitProperties.Instance.Mode.CLIENT),
                props.getNetwork().isSmartRouting(),
                toolkitProps.getCompact().getBasePackage()
        );
    }

    @Bean
    @ConditionalOnMissingBean(HazelcastInstance.class)
    @ConditionalOnProperty(prefix = "hazelcast.toolkit.instance", name = "mode", havingValue = "member")
    public HazelcastInstance hazelcastMemberInstance(HazelcastMemberFactory factory,
                                                     HazelcastClientProperties props,
                                                     HzToolkitProperties toolkitProps) {
        HzToolkitProperties.Member member = toolkitProps.getMember();
        HzToolkitProperties.Member.Network network = member.getNetwork();
        HzToolkitProperties.Member.Join join = network.getJoin();
        return factory.createMember(
                member.getInstanceName(),
                HazelcastConnectionSettingsResolver.clusterName(
                        toolkitProps, props, HzToolkitProperties.Instance.Mode.MEMBER),
                member.isLiteMember(),
                network.getPort(),
                network.isPortAutoIncrement(),
                network.getPublicAddress(),
                join.isAutoDetectionEnabled(),
                join.isMulticastEnabled(),
                HazelcastConnectionSettingsResolver.seedMembers(
                        toolkitProps, props, HzToolkitProperties.Instance.Mode.MEMBER),
                toolkitProps.getCompact().getBasePackage()
        );
    }

    @Bean
    @Order(0)
    @ConditionalOnClass(SpringManagedContext.class)
    @ConditionalOnMissingBean(name = "hazelcastSpringManagedContextMemberConfigCustomizer")
    public HazelcastMemberConfigCustomizer hazelcastSpringManagedContextMemberConfigCustomizer(
            ApplicationContext applicationContext) {
        return config -> {
            SpringManagedContext managedContext = new SpringManagedContext();
            managedContext.setApplicationContext(applicationContext);
            config.setManagedContext(managedContext);
        };
    }

    @Bean
    @Order(0)
    @ConditionalOnMissingBean(name = "hazelcastSlf4jLoggingMemberConfigCustomizer")
    public HazelcastMemberConfigCustomizer hazelcastSlf4jLoggingMemberConfigCustomizer() {
        return config -> {
            if (!config.getProperties().containsKey(HAZELCAST_LOGGING_TYPE)) {
                config.setProperty(HAZELCAST_LOGGING_TYPE, "slf4j");
            }
        };
    }

    @Bean
    public HazelcastMemberConfigCustomizer hazelcastMemberEnterpriseLicenseKeyCustomizer(
            HazelcastClientProperties props,
            HzToolkitProperties toolkitProps) {
        return config -> {
            String licenseKey = HazelcastConnectionSettingsResolver.enterpriseLicenseKey(toolkitProps, props);
            if (licenseKey != null && !licenseKey.isBlank()) {
                config.setProperty(ClusterProperty.ENTERPRISE_LICENSE_KEY.getName(), licenseKey);
            }
        };
    }

    @Bean
    @ConditionalOnBean(HazelcastInstance.class)
    public HzListenersAutoRegistrar hzListenersAutoRegistrar(HazelcastInstance hazelcastInstance,
                                                             ListableBeanFactory beanFactory) {
        return new HzListenersAutoRegistrar(hazelcastInstance, beanFactory);
    }
}
