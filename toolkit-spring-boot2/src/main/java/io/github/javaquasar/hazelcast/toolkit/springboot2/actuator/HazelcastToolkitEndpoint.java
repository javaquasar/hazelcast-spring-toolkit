package io.github.javaquasar.hazelcast.toolkit.springboot2.actuator;

import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastToolkitDiagnostics;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;

import java.util.Map;

/** Read-only operational diagnostics for the toolkit. */
@Endpoint(id = "hazelcastToolkit")
public final class HazelcastToolkitEndpoint implements AutoCloseable {

    private final HazelcastToolkitDiagnostics diagnostics;

    public HazelcastToolkitEndpoint(HazelcastToolkitDiagnostics diagnostics) {
        this.diagnostics = diagnostics;
    }

    @ReadOperation
    public Map<String, Object> read() {
        return diagnostics.read();
    }

    @Override
    public void close() {
        diagnostics.close();
    }
}
