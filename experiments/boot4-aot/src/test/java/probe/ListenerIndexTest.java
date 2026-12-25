package probe;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.EntryAddedListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aot.generate.ClassNameGenerator;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.GeneratedFiles;
import org.springframework.aot.generate.InMemoryGeneratedFiles;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.javapoet.ClassName;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class ListenerIndexTest {
    private static final String REGISTRAR = "hzListenersAutoRegistrar";
    private static final String INDEX = "META-INF/probe/listeners.tsv";

    @Test
    void indexesRenamedDefinitionWithoutInstantiatingBeansAndRejectsOpaqueListener() throws Exception {
        var beans = new DefaultListableBeanFactory();
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of("probe.indexed", true)));
        beans.registerSingleton("environment", environment);
        beans.registerBeanDefinition("client", new RootBeanDefinition(HazelcastInstance.class,
                () -> { throw new AssertionError("AOT instantiated the client"); }));
        var listener = new RootBeanDefinition(Events.class,
                () -> { throw new AssertionError("AOT instantiated the listener"); });
        beans.registerBeanDefinition("original", listener);
        assertEquals("client\n" + row("original"), generate(beans));
        beans.removeBeanDefinition("original");
        beans.registerBeanDefinition("renamed", listener);
        assertEquals("client\n" + row("renamed"), generate(beans));
        assertEquals(generate(beans), generate(beans));
        beans.registerBeanDefinition("opaque", new RootBeanDefinition(EntryAddedListener.class, Events::new));
        var failure = assertThrows(IllegalStateException.class, () -> generate(beans));
        assertEquals("Indeterminate listener bean: opaque", failure.getMessage());
    }

    @Test
    void closesReplacementWithoutClosingBorrowedClient(@TempDir Path temp) throws Exception {
        String cluster = "listener-index-" + UUID.randomUUID();
        var config = new Config().setClusterName(cluster);
        config.setProperty("hazelcast.operation.thread.count", "3");
        config.setProperty("hazelcast.operation.generic.thread.count", "2");
        config.setProperty("hazelcast.socket.server.bind.any", "false");
        var network = config.getNetworkConfig().setPort(0).setPortAutoIncrement(false);
        network.getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        network.getJoin().getAutoDetectionConfig().setEnabled(false);
        network.getJoin().getMulticastConfig().setEnabled(false);
        network.getJoin().getTcpIpConfig().setEnabled(false);
        var member = Hazelcast.newHazelcastInstance(config);
        try {
            var clientConfig = new ClientConfig().setClusterName(cluster);
            clientConfig.getNetworkConfig().addAddress(
                    "127.0.0.1:" + member.getCluster().getLocalMember().getAddress().getPort());
            clientConfig.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10000);
            try (var loader = indexLoader(temp, "client\n" + row("events") + row("alias"))) {
                var client = HazelcastClient.newHazelcastClient(clientConfig);
                try {
                    verifyCleanup(member, client, loader);
                    verifyRollback(client, temp);
                } finally {
                    client.shutdown();
                }
            }
        } finally {
            member.shutdown();
        }
    }

    private static void verifyCleanup(HazelcastInstance member, HazelcastInstance client, ClassLoader loader)
            throws InterruptedException {
        var map = client.<String, String>getMap("events");
        var control = new LinkedBlockingQueue<String>();
        UUID controlId = map.addEntryListener((EntryAddedListener<String, String>) event -> control.add(event.getKey()),
                false);
        var events = new Events();
        var source = member.<String, String>getMap("events");
        try (var context = new GenericApplicationContext()) {
            context.setClassLoader(loader);
            var beans = context.getDefaultListableBeanFactory();
            beans.registerSingleton("client", client);
            beans.registerSingleton("events", events);
            beans.registerAlias("events", "alias");
            beans.addBeanPostProcessor(ListenerIndex.adapter(beans));
            var raw = new HzListenersAutoRegistrar(client, beans);
            context.registerBean(REGISTRAR, HzListenersAutoRegistrar.class, () -> raw);
            context.refresh();
            var replacement = context.getBean(REGISTRAR, HzListenersAutoRegistrar.class);
            assertNotSame(raw, replacement);
            assertEquals(1, context.getBeansOfType(HzListenersAutoRegistrar.class).size());
            assertEquals(1, replacement.registrationCounts().get("map"));
            source.set("first", "value");
            assertEquals("first:value", events.seen.poll(10, SECONDS));
            assertEquals("first", control.poll(10, SECONDS));
            context.close();
            assertEquals(0, replacement.registrationCounts().get("map"));
            replacement.destroy();
            source.set("after", "close");
            assertEquals("after", control.poll(10, SECONDS));
            assertNull(events.seen.poll(500, MILLISECONDS));
        } finally {
            map.removeEntryListener(controlId);
        }
    }

    private static void verifyRollback(HazelcastInstance client, Path temp) throws Exception {
        String invalidRow = "invalid\t" + Invalid.class.getName() + "\tevents\ttrue\tfalse\n";
        try (var loader = indexLoader(temp, "client\n" + row("events") + invalidRow)) {
            var registrar = replacement(client, loader);
            var failure = assertThrows(IllegalStateException.class, registrar::afterSingletonsInstantiated);
            assertTrue(failure.getMessage().contains("must expose MapListener"));
            assertEquals(0, registrar.registrationCounts().get("map"));
            registrar.destroy();
        }
        try (var loader = indexLoader(temp, "client\n" + row("oldBeanName"))) {
            var failure = assertThrows(IllegalStateException.class,
                    replacement(client, loader)::afterSingletonsInstantiated);
            assertEquals("Stale listener descriptor: oldBeanName", failure.getMessage());
        }
    }

    private static HzListenersAutoRegistrar replacement(HazelcastInstance client, ClassLoader loader) {
        var beans = new DefaultListableBeanFactory();
        beans.setBeanClassLoader(loader);
        beans.registerSingleton("client", client);
        beans.registerSingleton("events", new Events());
        beans.registerSingleton("invalid", new Invalid());
        return (HzListenersAutoRegistrar) ListenerIndex.adapter(beans)
                .postProcessAfterInitialization(new HzListenersAutoRegistrar(client, beans), REGISTRAR);
    }

    private static String generate(DefaultListableBeanFactory beans) throws Exception {
        var files = new InMemoryGeneratedFiles();
        var context = new DefaultGenerationContext(new ClassNameGenerator(ClassName.get(ListenerIndexTest.class)), files);
        new ListenerIndex().processAheadOfTime(beans).applyTo(context, null);
        return files.getGeneratedFileContent(GeneratedFiles.Kind.RESOURCE, INDEX);
    }

    private static URLClassLoader indexLoader(Path root, String content) throws Exception {
        var index = root.resolve(INDEX);
        Files.createDirectories(index.getParent());
        Files.writeString(index, content);
        return new URLClassLoader(new URL[]{root.toUri().toURL()}, ListenerIndexTest.class.getClassLoader());
    }

    private static String row(String name) {
        return name + "\t" + Events.class.getName() + "\tevents\ttrue\tfalse\n";
    }

    @HzIMapListener(map = "events")
    static final class Invalid {}
}
