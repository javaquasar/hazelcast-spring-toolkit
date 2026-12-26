package io.github.javaquasar.hazelcast.toolkit.boot4;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.map.listener.MapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.springboot4.config.HazelcastToolkitAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;

import java.lang.annotation.Annotation;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.same;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ListenerAotTest {
    private static final String REGISTRAR = "hzListenersAutoRegistrar";
    private static final String KEY = "io.github.javaquasar.hazelcast.toolkit.listenerIndex.v1";
    private static final String PATH = "META-INF/hazelcast-toolkit/listeners-v1.tsv";
    private static final String ROW = "events\t" + Events.class.getName() + "\torders\ttrue\tfalse\n";
    private static final String INDEX = "client\n" + ROW;

    @TempDir Path root;
    private final HazelcastInstance client = mock(HazelcastInstance.class);
    private final HazelcastToolkitAutoConfiguration config = new HazelcastToolkitAutoConfiguration();

    @HzIMapListener(map = "orders")
    static class Events implements MapListener, Runnable {
        public void run() {}
    }

    private static class Factory extends DefaultListableBeanFactory {
        boolean forbidDiscovery;
        int annotationQueries;
        int singletonQueries;

        @Override
        public Map<String, Object> getBeansWithAnnotation(Class<? extends Annotation> annotation) {
            if (forbidDiscovery) throw new AssertionError("Global annotation discovery");
            annotationQueries++;
            return super.getBeansWithAnnotation(annotation);
        }

        @Override
        public String[] getSingletonNames() {
            if (forbidDiscovery) throw new AssertionError("Global singleton discovery");
            singletonQueries++;
            return super.getSingletonNames();
        }
    }

    private Factory factory(ClassLoader loader, String selection) throws Exception {
        Factory factory = new Factory();
        factory.setBeanClassLoader(loader);
        factory.registerSingleton("client", client);
        var definition = new RootBeanDefinition(HzListenersAutoRegistrar.class);
        if (selection != null) {
            definition.setAttribute(KEY, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(selection.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        }
        factory.registerBeanDefinition(REGISTRAR, definition);
        return factory;
    }

    private URLClassLoader resource(String content) throws Exception {
        Files.createDirectories(root.resolve(PATH).getParent());
        Files.writeString(root.resolve(PATH), content);
        return new URLClassLoader(new URL[]{root.toUri().toURL()}, getClass().getClassLoader());
    }

    @Test
    @SuppressWarnings("unchecked")
    void onlySelectedContextUsesNamedLookupAndRegistersManagedProxy() throws Exception {
        try (var loader = resource(INDEX)) {
            var selected = factory(loader, INDEX);
            var ordinary = factory(loader, null);
            var registrar = config.hzListenersAutoRegistrar(client, selected);
            var other = config.hzListenersAutoRegistrar(client, ordinary);
            var proxy = new ProxyFactory(new Events()).getProxy();
            selected.registerSingleton("events", proxy);
            IMap<Object, Object> map = mock(IMap.class);
            when(client.getMap("orders")).thenReturn(map);
            when(map.addEntryListener(any(MapListener.class), eq(true))).thenReturn(UUID.randomUUID());

            selected.forbidDiscovery = true;
            registrar.afterSingletonsInstantiated();
            verify(map).addEntryListener(same((MapListener) proxy), eq(true));
            registrar.destroy();

            other.afterSingletonsInstantiated();
            assertThat(ordinary.annotationQueries).isEqualTo(3);
            assertThat(ordinary.singletonQueries).isPositive();
            other.destroy();
        }
    }

    @Test
    void missingOrDuplicateResourcesCannotFallBackToDiscovery() throws Exception {
        var empty = factory(getClass().getClassLoader(), INDEX);
        rejected(empty, "Missing listener index");
        try (var loader = resource(INDEX);
             var child = new URLClassLoader(loader.getURLs(), loader)) {
            rejected(factory(child, INDEX), "Duplicate listener index");
        }
    }

    @Test
    void digestCatchesRemovalOfAnOtherwiseValidRow() throws Exception {
        try (var loader = resource(INDEX)) {
            rejected(factory(loader, INDEX + ROW.replace("events", "second")), "digest mismatch");
        }
    }

    @Test
    void malformedOrStaleRowsFailBeforeRegistration() throws Exception {
        for (String invalid : new String[]{"client\n", INDEX.stripTrailing(), INDEX + ROW, INDEX + "bad\n",
                INDEX.replace("true", "1"), INDEX.replace("orders", "other"), INDEX.replace("false", "true"),
                INDEX.replace("events", "renamed"), INDEX.replace(Events.class.getName(), "OldType")}) {
            try (var loader = resource(invalid)) {
                var beans = factory(loader, invalid);
                beans.registerSingleton("events", new Events());
                rejected(beans, "listener");
            }
        }
    }

    @Test
    void cannotRedirectRegistrationsToAnotherInstance() throws Exception {
        String other = INDEX.replace("client", "other");
        try (var loader = resource(other)) {
            var beans = factory(loader, other);
            beans.registerSingleton("other", mock(HazelcastInstance.class));
            rejected(beans, "Stale listener client");
        }
    }

    @Test
    void validatesExposedInterfacesOfAllProxiesBeforeAddingAnyListener() throws Exception {
        String two = INDEX + ROW.replace("events", "second");
        try (var loader = resource(two)) {
            var beans = factory(loader, two);
            beans.registerSingleton("events", new Events());
            var proxy = new ProxyFactory(new Events());
            proxy.setInterfaces(Runnable.class);
            beans.registerSingleton("second", proxy.getProxy());
            rejected(beans, "Stale listener descriptor: second");
        }
    }

    private void rejected(Factory beans, String reason) {
        var registrar = config.hzListenersAutoRegistrar(client, beans);
        beans.forbidDiscovery = true;
        assertThatThrownBy(registrar::afterSingletonsInstantiated)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(reason);
        verifyNoInteractions(client);
    }
}
