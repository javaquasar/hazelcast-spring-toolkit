package io.github.javaquasar.hazelcast.toolkit.boot3;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.RoutingMode;
import com.hazelcast.cluster.Cluster;
import com.hazelcast.cluster.Member;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent;
import com.hazelcast.core.LifecycleListener;
import com.hazelcast.core.LifecycleService;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;
import io.github.javaquasar.hazelcast.toolkit.spring.actuator.HazelcastToolkitDiagnostics;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class HazelcastToolkitDiagnosticsTest {

    interface ClientView extends HazelcastInstance {
        ClientConfig getClientConfig();
    }

    @Test
    void allowlistNeverTouchesCachesOrExposesNamesDuringDisconnect() {
        var client = mock(ClientView.class);
        var config = new ClientConfig().setClusterName("secret-cluster");
        config.setInstanceName("secret-client");
        config.getNetworkConfig().addAddress("192.0.2.31:5701")
                .getClusterRoutingConfig().setRoutingMode(RoutingMode.SINGLE_MEMBER);
        config.getSerializationConfig().getCompactSerializationConfig().addClass(PrivateRecord.class);
        when(client.getClientConfig()).thenReturn(config);
        // A 5.7 client exposes a Config view too, so its presence does not indicate member mode.
        when(client.getConfig()).thenReturn(new com.hazelcast.config.Config());
        var lifecycle = mock(LifecycleService.class);
        var registration = UUID.randomUUID();
        when(client.getLifecycleService()).thenReturn(lifecycle);
        when(lifecycle.isRunning()).thenReturn(true);
        when(lifecycle.addLifecycleListener(any())).thenReturn(registration);
        var cluster = mock(Cluster.class);
        when(client.getCluster()).thenReturn(cluster);
        when(cluster.getMembers()).thenReturn(Set.of(mock(Member.class)));
        var beans = new DefaultListableBeanFactory();
        var cacheManager = mock(javax.cache.CacheManager.class);
        beans.registerSingleton("secret-manager", cacheManager);
        var lazy = new RootBeanDefinition(org.springframework.cache.CacheManager.class,
                () -> { throw new AssertionError("Must not create a cache manager"); });
        lazy.setLazyInit(true);
        beans.registerBeanDefinition("lazy", lazy);
        var properties = new HzToolkitProperties();
        properties.setEnterpriseLicenseKey("secret-license");
        properties.getActuator().getNearCacheCheck().setEntityId("secret-key");
        try (var diagnostics = new HazelcastToolkitDiagnostics(client, beans, properties)) {
            var listener = ArgumentCaptor.forClass(LifecycleListener.class);
            verify(lifecycle).addLifecycleListener(listener.capture());
            clearInvocations(client);
            var view = diagnostics.read();
            assertThat(view).containsOnlyKeys("status", "mode", "memberCount", "dataMemberCount",
                    "liteMemberCount", "routing", "cacheProviders", "listeners", "compact");
            assertThat(view).containsEntry("mode", "client").containsEntry("status", "UP")
                    .containsEntry("routing", "SINGLE_MEMBER").containsEntry("memberCount", 1)
                    .containsEntry("compact", Map.of("registrations", 1));
            assertThat(view.toString()).contains("JCACHE").doesNotContain("secret", "192.0.2.31", "PrivateRecord");
            listener.getValue().stateChanged(new LifecycleEvent(LifecycleEvent.LifecycleState.CLIENT_DISCONNECTED));
            assertThat(diagnostics.read()).containsEntry("status", "DOWN").containsEntry("memberCount", -1);
            listener.getValue().stateChanged(new LifecycleEvent(LifecycleEvent.LifecycleState.CLIENT_CONNECTED));
            assertThat(diagnostics.read()).containsEntry("status", "UP");
            verify(client, times(2)).getCluster();
            verify(client, atMost(6)).getLocalEndpoint();
            verify(client, atMost(3)).getLifecycleService();
            verifyNoMoreInteractions(client);
            verifyNoInteractions(cacheManager);
            verify(cluster, times(2)).getMembers();
            verifyNoMoreInteractions(cluster);
        }
        verify(lifecycle).removeLifecycleListener(registration);
    }

    @Test
    void unavailableInstanceIsReportedWithoutExceptionText() {
        var instance = mock(HazelcastInstance.class);
        when(instance.getName()).thenThrow(new IllegalStateException("secret-instance"));
        when(instance.getCluster()).thenThrow(new IllegalStateException("secret-address"));
        when(instance.getConfig()).thenThrow(new IllegalStateException("secret-config"));
        try (var diagnostics = new HazelcastToolkitDiagnostics(instance, new DefaultListableBeanFactory(),
                new HzToolkitProperties())) {
            var view = diagnostics.read();
            assertThat(view).containsEntry("status", "DOWN").containsEntry("memberCount", -1);
            assertThat(view.toString()).doesNotContain("secret");
        }
    }

    record PrivateRecord(String value) {}
}
