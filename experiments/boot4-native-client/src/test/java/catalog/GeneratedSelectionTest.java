package catalog;

import catalog.model.BookCodec;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.EntryAddedListener;
import com.hazelcast.topic.Message;
import com.hazelcast.topic.MessageListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzTopicListener;
import org.junit.jupiter.api.Test;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationContextInitializedEvent;
import org.springframework.context.ApplicationListener;

import java.lang.reflect.Proxy;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneratedSelectionTest {
    private static final String STOP = "TEST_STOP_BEFORE_CLIENT";
    private static final String INVALID = "CATALOG_INDEX_INVALID: ";
    private static final String CODEC_TYPES = ": catalog.model.Book requires catalog.model.BookCodec";

    @Test
    void unmodifiedGeneratedContextReachesClientCreation() {
        failsWith(STOP, beans -> {}, false);
    }

    @Test
    void rejectsDynamicallyRegisteredMapListenerDefinition() {
        failsWith(INVALID + "unsupported bean definition extraMapListener",
                beans -> beans.registerBeanDefinition("extraMapListener", neverCreate(ExtraMapListener.class)), false);
    }

    @Test
    void generationOnlyInfrastructureNameDoesNotAdmitARuntimeListener() {
        String name = "org.springframework.context.annotation.internalAutowiredAnnotationProcessor";
        failsWith(INVALID + "unsupported bean definition " + name,
                beans -> beans.registerBeanDefinition(name, neverCreate(ExtraMapListener.class)), false);
    }

    @Test
    void rejectsDynamicallyRegisteredTopicListenerSingleton() {
        String name = "org.springframework.extraTopicListener";
        failsWith(INVALID + "unsupported singleton " + name,
                beans -> beans.registerSingleton(name, new ExtraTopicListener()), false);
    }

    @Test
    void rejectsListenerAddedByALaterFactoryPostProcessor() {
        failsWith(INVALID + "unsupported singleton lateListener",
                beans -> beans.registerSingleton("lateListener", new ExtraMapListener()), true);
    }

    @Test
    void missingBookCodecHasSpecificDiagnostic() {
        failsWith("CATALOG_BOOK_CODEC_MISSING" + CODEC_TYPES, beans -> beans.removeBeanDefinition("bookCodec"), false);
    }

    @Test
    void ambiguousBookCodecHasSpecificDiagnostic() {
        failsWith("CATALOG_BOOK_CODEC_AMBIGUOUS" + CODEC_TYPES,
                beans -> beans.registerBeanDefinition("duplicateCodec", neverCreate(BookCodec.class)), false);
    }

    @Test
    void wrongBookCodecHasSpecificDiagnostic() {
        failsWith("CATALOG_BOOK_CODEC_MISMATCH" + CODEC_TYPES, beans -> {
            beans.removeBeanDefinition("bookCodec");
            beans.registerBeanDefinition("bookCodec", neverCreate(Object.class));
        }, false);
    }

    @Test
    void rejectsScannerFactoryAndRegistrarOverridesAtTheirGeneratedNames() {
        for (String name : new String[]{"catalogIndexedScanner", "hazelcastClientFactory", "hzListenersAutoRegistrar"}) {
            failsWith(INVALID + name, beans -> {
                var definition = (RootBeanDefinition) beans.getBeanDefinition(name);
                definition.setInstanceSupplier(() -> {
                    throw new AssertionError("Unexpected override instantiation: " + name);
                });
            }, false);
        }
    }

    @Test
    void rejectsSuppliedHazelcastInstance() {
        failsWith(INVALID + HazelcastInstance.class.getName(), beans -> {
            var instance = Proxy.newProxyInstance(HazelcastInstance.class.getClassLoader(),
                    new Class<?>[]{HazelcastInstance.class}, (proxy, method, args) -> {
                        throw new AssertionError("Unexpected use of a supplied client");
                    });
            beans.registerSingleton("borrowedClient", instance);
        }, false);
    }

    @Test
    void rejectsUnsupportedListenerScopes() {
        for (String scope : new String[]{"prototype", "request"}) {
            failsWith(INVALID + "catalogReady", beans -> beans.getBeanDefinition("catalogReady").setScope(scope), false);
        }
    }

    private static RootBeanDefinition neverCreate(Class<?> type) {
        var definition = new RootBeanDefinition(type);
        definition.setInstanceSupplier(() -> {
            throw new AssertionError("Unexpected bean instantiation: " + type.getName());
        });
        return definition;
    }

    private static void failsWith(String diagnostic, Consumer<DefaultListableBeanFactory> mutation, boolean late) {
        assertTrue(AotDetector.useGeneratedArtifacts(), "Run against the real generated context");
        var application = new SpringApplication(CatalogClient.class);
        application.setMainApplicationClass(CatalogClient.class);
        application.addListeners((ApplicationListener<ApplicationContextInitializedEvent>) event -> {
            var context = event.getApplicationContext();
            var beans = (DefaultListableBeanFactory) context.getBeanFactory();
            assertTrue(beans.containsBeanDefinition("catalogIndexedScanner"), "Generated initializer did not run");
            if (!late) mutation.accept(beans);
            context.addBeanFactoryPostProcessor(factory -> {
                if (late) mutation.accept(beans);
                // This executes after the catalog hook; never attempt a network connection in these tests.
                factory.addBeanPostProcessor(new InstantiationAwareBeanPostProcessor() {
                    @Override
                    public Object postProcessBeforeInstantiation(Class<?> type, String name) {
                        if ("hazelcastInstance".equals(name)) throw new IllegalStateException(STOP);
                        return null;
                    }
                });
            });
        });

        var failure = assertThrows(Exception.class, () -> {
            try (var ignored = application.run("--spring.main.banner-mode=off")) {
                throw new AssertionError("Generated context did not stop");
            }
        });
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (diagnostic.equals(cause.getMessage())) return;
        }
        throw new AssertionError("Expected generated startup failure: " + diagnostic, failure);
    }

    @HzIMapListener(map = "extra-map", includeValue = true)
    static final class ExtraMapListener implements EntryAddedListener<String, String> {
        @Override
        public void entryAdded(EntryEvent<String, String> event) {
            throw new AssertionError("Unexpected map callback");
        }
    }

    @HzTopicListener(topic = "extra-topic")
    static final class ExtraTopicListener implements MessageListener<String> {
        @Override
        public void onMessage(Message<String> message) {
            throw new AssertionError("Unexpected topic callback");
        }
    }
}
