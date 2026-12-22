package io.github.javaquasar.hazelcast.toolkit.springboot4.actuator;

import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastHealthSnapshot;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

public class HazelcastToolkitHealthIndicator implements HealthIndicator, AutoCloseable {

    private final HazelcastHealthSnapshot.Monitor monitor;
    private final boolean requireDataMember;

    public HazelcastToolkitHealthIndicator(HazelcastInstance hazelcastInstance) {
        this(hazelcastInstance, false);
    }

    public HazelcastToolkitHealthIndicator(HazelcastInstance hazelcastInstance, boolean requireDataMember) {
        this.monitor = new HazelcastHealthSnapshot.Monitor(hazelcastInstance);
        this.requireDataMember = requireDataMember;
    }

    @Override
    public void close() {
        monitor.close();
    }

    @Override
    public Health health() {
        try {
            HazelcastHealthSnapshot snapshot = monitor.capture(requireDataMember);
            return (snapshot.up() ? Health.up() : Health.down()).withDetails(snapshot.details()).build();
        } catch (RuntimeException ex) {
            return Health.down(ex).withDetail("instanceName", "unknown").build();
        }
    }
}
