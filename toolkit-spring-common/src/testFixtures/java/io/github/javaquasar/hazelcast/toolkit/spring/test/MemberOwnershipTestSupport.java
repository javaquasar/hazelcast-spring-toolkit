package io.github.javaquasar.hazelcast.toolkit.spring.test;

import com.hazelcast.config.Config;
import com.hazelcast.config.InvalidConfigurationException;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.core.LifecycleEvent;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastMemberConfigCustomizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

@Timeout(90)
public abstract class MemberOwnershipTestSupport {

    private static ApplicationContextRunner member(String cluster) {
        return new ApplicationContextRunner()
                .withUserConfiguration(MemberMapBindingTestSupport.Application.class)
                .withPropertyValues("hazelcast.toolkit.instance.mode=member",
                        "hazelcast.toolkit.cluster-name=" + cluster,
                        "management.metrics.use-global-registry=false")
                .withBean("localOnly", HazelcastMemberConfigCustomizer.class, () -> MemberOwnershipTestSupport::local);
    }

    private static void local(Config config) {
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        var join = network.getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(false);
    }

    @Test
    protected void existingMemberIsNeverAdoptedEvenWithoutJCache() throws Exception {
        String name = "owner-" + UUID.randomUUID();
        var config = new Config().setInstanceName(name).setClusterName(name);
        local(config);
        var owner = Hazelcast.newHazelcastInstance(config);
        try (var loader = new FilteredClassLoader("javax.cache")) {
            owner.getMap("orders").put("sentinel", "original");
            String property = "hazelcast.toolkit.member.instance-name=" + name;
            assertCollision(member("other-" + name).withPropertyValues(property), owner);
            assertCollision(member(name).withClassLoader(loader)
                    .withBean("rename", HazelcastMemberConfigCustomizer.class, () -> c -> c.setInstanceName(name)), owner);
            assertCollision(member(name).withPropertyValues(property,
                    "hazelcast.toolkit.member.maps[0].name=orders",
                    "hazelcast.toolkit.member.maps[0].time-to-live-seconds=30"), owner);
        } finally {
            owner.shutdown();
        }
    }

    private static void assertCollision(ApplicationContextRunner runner, HazelcastInstance owner) {
        runner.run(context -> assertNameCollision(context.getStartupFailure(), owner.getName()));
        assertThat(owner.getLifecycleService().isRunning()).isTrue();
        assertThat(Hazelcast.getHazelcastInstanceByName(owner.getName())).isSameAs(owner);
        assertThat(owner.getConfig().getClusterName()).isEqualTo(owner.getName());
        assertThat(owner.getMap("orders").get("sentinel")).isEqualTo("original");
    }

    private static void assertNameCollision(Throwable failure, String name) {
        assertThat(failure).hasRootCauseInstanceOf(InvalidConfigurationException.class);
        assertThat(NestedExceptionUtils.getMostSpecificCause(failure)).hasMessageContaining(name);
    }

    @Test
    protected void onlyTheWinningContextCanStopARacingMember() throws Exception {
        String name = "race-" + UUID.randomUUID();
        var ready = new CyclicBarrier(2);
        var rejected = new CountDownLatch(1);
        var winners = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(2);
        try {
            Runnable start = () -> member(name)
                    .withBean("race", HazelcastMemberConfigCustomizer.class, () -> config -> {
                        config.setInstanceName(name);
                        try {
                            ready.await(20, SECONDS);
                        } catch (Exception ex) {
                            throw new AssertionError(ex);
                        }
                    })
                    .run(context -> {
                        if (context.getStartupFailure() != null) {
                            assertNameCollision(context.getStartupFailure(), name);
                            rejected.countDown();
                        } else {
                            winners.incrementAndGet();
                            assertThat(rejected.await(20, SECONDS)).isTrue();
                            var winner = context.getBean(HazelcastInstance.class);
                            assertThat(winner.getLifecycleService().isRunning()).isTrue();
                            assertThat(Hazelcast.getHazelcastInstanceByName(name)).isSameAs(winner);
                        }
                    });
            var first = pool.submit(start);
            var second = pool.submit(start);
            first.get(60, SECONDS);
            second.get(60, SECONDS);
            assertThat(winners.get()).isEqualTo(1);
            assertThat(Hazelcast.getHazelcastInstanceByName(name)).isNull();
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(15, SECONDS)).isTrue();
        }
    }

    @Test
    protected void failedRefreshClosesOwnedClientBeforeReplacement() {
        String name = "client-refresh-" + UUID.randomUUID();
        var config = new Config().setClusterName(name);
        local(config);
        var server = Hazelcast.newHazelcastInstance(config);
        var failed = new AtomicReference<HazelcastInstance>();
        var replacement = new AtomicReference<HazelcastInstance>();
        try {
            int port = server.getCluster().getLocalMember().getAddress().getPort();
            var client = new ApplicationContextRunner()
                    .withUserConfiguration(MemberMapBindingTestSupport.Application.class)
                    .withPropertyValues("hazelcast.toolkit.cluster-name=" + name,
                            "hazelcast.toolkit.network.seed-members[0]=127.0.0.1:" + port,
                            "hazelcast.toolkit.client.retry.cluster-connect-timeout-millis=10000",
                            "management.metrics.use-global-registry=false");
            client.withBean(FailingClient.class, () -> new FailingClient(failed))
                    .run(context -> {
                        assertThat(context.getStartupFailure()).hasMessageContaining("failure after client creation");
                        assertThat(failed.get()).isNotNull();
                        assertThat(failed.get().getLifecycleService().isRunning()).isFalse();
                    });
            client.run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(HazelcastInstance.class);
                var instance = context.getBean(HazelcastInstance.class);
                replacement.set(instance);
                assertThat(instance).isNotSameAs(failed.get());
                assertThat(instance.getLifecycleService().isRunning()).isTrue();
                assertThat(instance.getCluster().getMembers()).containsExactly(server.getCluster().getLocalMember());
            });
            assertThat(replacement.get().getLifecycleService().isRunning()).isFalse();
            assertThat(server.getLifecycleService().isRunning()).isTrue();
        } finally {
            for (var instance : new HazelcastInstance[]{failed.get(), replacement.get(), server}) {
                if (instance != null && instance.getLifecycleService().isRunning()) instance.shutdown();
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    record FailingClient(AtomicReference<HazelcastInstance> client) {
        @Bean
        SmartInitializingSingleton failAfterStartup(HazelcastInstance instance) {
            return () -> {
                assertThat(instance.getLifecycleService().isRunning()).isTrue();
                client.set(instance);
                throw new IllegalStateException("failure after client creation");
            };
        }
    }

    @Test
    protected void ownedAndBorrowedInstancesHaveDifferentShutdownResponsibilities() {
        for (boolean fail : new boolean[]{false, true}) {
            String name = "lifecycle-" + UUID.randomUUID();
            var stops = new AtomicInteger();
            var runner = member(name).withBean(Observation.class, () -> new Observation(fail, stops));
            runner.run(context -> {
                if (fail) assertThat(context.getStartupFailure()).hasMessageContaining("failure after member creation");
                else assertThat(context).hasNotFailed();
            });
            assertThat(stops.get()).isEqualTo(1);

            var config = new Config().setClusterName(name);
            local(config);
            var external = Hazelcast.newHazelcastInstance(config);
            try {
                runner.withBean(Borrowed.class, () -> new Borrowed(external)).run(context -> {
                    if (fail) assertThat(context.getStartupFailure()).hasMessageContaining("failure after member creation");
                    else assertThat(context.getBean(HazelcastInstance.class)).isSameAs(external);
                });
                assertThat(external.getLifecycleService().isRunning()).isTrue();
                assertThat(stops.get()).isEqualTo(1);
            } finally {
                external.shutdown();
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    record Observation(boolean fail, AtomicInteger stops) {
        @Bean
        SmartInitializingSingleton observe(HazelcastInstance instance) {
            return () -> {
                instance.getLifecycleService().addLifecycleListener(event -> {
                    if (event.getState() == LifecycleEvent.LifecycleState.SHUTDOWN) stops.incrementAndGet();
                });
                if (fail) throw new IllegalStateException("failure after member creation");
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Borrowed {
        private final HazelcastInstance external;

        Borrowed(HazelcastInstance external) {
            this.external = external;
        }

        @Bean(destroyMethod = "")
        HazelcastInstance externalMember() {
            return external;
        }
    }
}
