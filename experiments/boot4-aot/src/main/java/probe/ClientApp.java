package probe;

import com.hazelcast.config.ClassFilter;
import com.hazelcast.config.JavaSerializationFilterConfig;
import com.hazelcast.config.SerializationConfig;
import com.hazelcast.core.EntryEvent;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.listener.EntryAddedListener;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzIMapListener;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastClientConfigCustomizer;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import org.springframework.aot.AotDetector;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.ApplicationContextFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.Environment;
import probe.model.Letter;
import probe.model.LetterCodec;

import java.lang.annotation.Annotation;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

import static java.util.concurrent.TimeUnit.SECONDS;

@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
public class ClientApp {
    @Bean
    @ConditionalOnProperty(name = "probe.indexed", havingValue = "true")
    ClassScanner indexedScanner(Environment environment) {
        return CompactIndex.scanner(environment);
    }

    @Bean
    static BeanPostProcessor discoveryGuard() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof ClassScanner && AotDetector.useGeneratedArtifacts()
                        && !(bean instanceof CompactIndex.IndexedScanner)) {
                    throw new IllegalStateException("RUNTIME_COMPACT_SCAN");
                }
                return bean;
            }
        };
    }

    @Bean
    LetterCodec codec() { return new LetterCodec("wire:"); }

    @Bean
    Events events() { return new Events(); }

    @Bean
    @ConditionalOnProperty(name = {"probe.processing", "probe.omitListener"}, havingValue = "true")
    OtherEvents otherEvents() { return new OtherEvents(); }

    @HzIMapListener(map = "other-events", includeValue = true)
    public static final class OtherEvents implements EntryAddedListener<String, String> {
        final LinkedBlockingQueue<String> seen = new LinkedBlockingQueue<>();

        @Override
        public void entryAdded(EntryEvent<String, String> event) {
            seen.add(event.getKey() + ":" + event.getValue());
        }
    }

    static void denyFallback(SerializationConfig config) {
        config.getCompactSerializationConfig().setZeroConfigFilter(new JavaSerializationFilterConfig()
                .setBlacklist(new ClassFilter().addClasses(Letter.class.getName())));
    }

    @Bean
    HazelcastClientConfigCustomizer clientRules() {
        return config -> {
            if (Boolean.getBoolean("probe.processing")) throw new IllegalStateException("Build-time connection");
            denyFallback(config.getSerializationConfig());
            config.getMetricsConfig().setEnabled(false);
            config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10000);
            config.setProperty("hazelcast.client.invocation.timeout.seconds", "10");
        };
    }

    public static void main(String[] args) throws Exception {
        if (Boolean.getBoolean("probe.processing")) {
            SpringApplication.run(ClientApp.class);
            throw new IllegalStateException("AOT hook did not intercept startup");
        }
        String token = args[2];
        if (Boolean.getBoolean("probe.stalled")) {
            System.out.println("STALL " + token);
            Thread.sleep(60_000);
        }
        boolean nativeProcess = "runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"));
        if (args.length > 3 && args[3].equals("native")) {
            check(nativeProcess, "Expected native executable");
        }
        var beans = new DiscoveryGuard();
        var application = new SpringApplication(ClientApp.class);
        application.setApplicationContextFactory(ApplicationContextFactory.of(() -> AotDetector.useGeneratedArtifacts()
                ? new GenericApplicationContext(beans) : new AnnotationConfigApplicationContext(beans)));
        try (var app = application.run(
                "--hazelcast.toolkit.cluster-name=" + args[0],
                "--hazelcast.toolkit.network.seed-members[0]=" + args[1])) {
            var client = app.getBean(HazelcastInstance.class);
            var registrar = app.getBean(ListenerIndex.REGISTRAR, HzListenersAutoRegistrar.class);
            var selection = beans.getBeanDefinition(ListenerIndex.REGISTRAR).getAttribute(ListenerIndex.ATTRIBUTE);
            if (nativeProcess || Boolean.getBoolean("spring.aot.enabled")) {
                check(AotDetector.useGeneratedArtifacts(), "AOT disabled");
                check(selection instanceof String digest && digest.matches("[0-9a-f]{64}")
                        && app.containsBean("indexedScanner"), "Generated initialization required");
            } else {
                check(selection == null && beans.annotationDiscovery && beans.singletonDiscovery,
                        "Ordinary listener discovery required");
            }
            var events = app.getBean(Events.class);
            var codec = app.getBean(LetterCodec.class);
            check(registrar.getClass() == HzListenersAutoRegistrar.class
                    && app.getBeansOfType(HzListenersAutoRegistrar.class).size() == 1, "Expected one original registrar");
            check(registrar.registrationCounts().get("map") == 1, "Expected one map registration");
            var letters = client.<String, Letter>getMap("letters");
            try {
                letters.setAsync("request", new Letter(token)).toCompletableFuture().get(10, SECONDS);
            } catch (Exception failure) {
                if (Boolean.getBoolean("probe.omitCompact")) {
                    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                        if (cause instanceof com.hazelcast.nio.serialization.HazelcastSerializationException
                                && cause.toString().contains(Letter.class.getName())) {
                            throw new IllegalStateException("Missing generated Letter registration", failure);
                        }
                    }
                }
                throw failure;
            }
            System.out.println("READY " + token + " " + client.getLocalEndpoint().getUuid());
            check(("reply:" + token).equals(new java.io.BufferedReader(
                    new java.io.InputStreamReader(System.in)).readLine()), "Missing member acknowledgement");
            check(new Letter("answer:" + token).equals(letters.getAsync("reply").toCompletableFuture()
                    .get(10, SECONDS)), "Wrong reply");
            check(codec.reads.get() > 0 && codec.writes.get() > 0, "Managed codec bypassed");
            if (app.containsBean("otherEvents")) {
                var other = app.getBean(OtherEvents.class);
                check((token + ":control").equals(other.seen.poll(5, SECONDS)), "Missing other-map control event");
            }
            checkEvent(token, events.seen.poll(10, SECONDS));
            check(events.seen.poll(1, SECONDS) == null, "Duplicate event");
            System.out.println("CLIENT_OK " + token + " " + client.getLocalEndpoint().getUuid());
        }
    }

    static void checkEvent(String token, String event) {
        check(event != null, "Missing listener event");
        check((token + ":event").equals(event), "Wrong listener event");
    }

    private static final class DiscoveryGuard extends DefaultListableBeanFactory {
        private boolean annotationDiscovery;
        private boolean singletonDiscovery;

        @Override
        public Map<String, Object> getBeansWithAnnotation(Class<? extends Annotation> annotation) {
            if (fromRegistrar()) annotationDiscovery = true;
            return super.getBeansWithAnnotation(annotation);
        }

        @Override
        public String[] getSingletonNames() {
            if (fromRegistrar()) singletonDiscovery = true;
            return super.getSingletonNames();
        }

        private static boolean fromRegistrar() {
            for (var frame : Thread.currentThread().getStackTrace()) {
                if (frame.getClassName().equals(HzListenersAutoRegistrar.class.getName())) {
                    check(!AotDetector.useGeneratedArtifacts(), "GLOBAL_LISTENER_DISCOVERY");
                    return true;
                }
            }
            return false;
        }
    }

    static void check(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
