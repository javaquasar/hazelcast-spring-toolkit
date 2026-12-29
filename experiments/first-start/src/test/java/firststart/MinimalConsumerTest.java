package firststart;

import com.hazelcast.config.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.SpringBootVersion;
import org.springframework.util.ClassUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MinimalConsumerTest {
    @Test
    void rejectsFixedPortsAndDiscoveryBeforeStartup() {
        var config = new Config();
        var customizer = new FirstStart().localOnly();
        var network = config.getNetworkConfig();
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        assertThrows(IllegalStateException.class, () -> customizer.customize(config));
        network.setPort(0);
        join.getTcpIpConfig().setEnabled(true);
        assertThrows(IllegalStateException.class, () -> customizer.customize(config));
    }

    @Test
    @Timeout(90)
    void memberStartsWithoutOptionalIntegrations() throws Exception {
        String boot = SpringBootVersion.getVersion();
        assertEquals(System.getProperty("minimal.boot"), boot);
        var loader = getClass().getClassLoader();
        assertEquals(boot.startsWith("3."), ClassUtils.isPresent("javax.cache.CacheManager", loader));
        for (String type : new String[] {"javax.persistence.EntityManagerFactory", "jakarta.persistence.EntityManagerFactory",
                "org.springframework.boot.health.contributor.HealthIndicator",
                "org.springframework.boot.actuate.health.HealthIndicator", "io.micrometer.core.instrument.MeterRegistry",
                "org.springframework.web.context.WebApplicationContext", "com.hazelcast.spring.context.SpringManagedContext"}) {
            assertFalse(ClassUtils.isPresent(type, loader), type);
        }
        FirstStart.main(new String[0]);
    }
}
