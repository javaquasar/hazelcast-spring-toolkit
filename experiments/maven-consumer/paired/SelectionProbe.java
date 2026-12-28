package smoke;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.spring.listener.HzListenersAutoRegistrar;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.HazelcastClientRegistry;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings.Binding;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.support.GenericApplicationContext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static smoke.StarterProbe.require;

/** The three pre-opt-in outcomes must stay observable on both optional API graphs. */
public final class SelectionProbe {
    public static void main(String[] args) throws Exception {
        StarterProbe.verifyOrigin("hazelcast-toolkit-spring-boot3", HazelcastClientRegistry.class);
        var resources = new ArrayList<HazelcastInstance>();
        try {
            var orders = connect("orders-" + args[1], resources);
            var catalog = connect("catalog-" + args[1], resources);
            exercise(args[2], orders, catalog);
        } finally {
            Collections.reverse(resources);
            resources.forEach(HazelcastInstance::shutdown);
        }
        System.out.println("PAIR_OK 3 " + args[1] + " " + args[2]);
    }

    private static HazelcastInstance connect(String name, List<HazelcastInstance> resources) {
        var member = StarterProbe.startMember(name);
        resources.add(member);
        var local = member.getCluster().getLocalMember();
        var config = new ClientConfig().setClusterName(name);
        config.getNetworkConfig().addAddress("127.0.0.1:" + local.getAddress().getPort());
        config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
        var client = HazelcastClient.newHazelcastClient(config);
        resources.add(client);
        require(client.getCluster().getMembers().iterator().next().getUuid().equals(local.getUuid()), "Wrong cluster");
        return client;
    }

    private static void exercise(String mode, HazelcastInstance orders, HazelcastInstance catalog) throws Exception {
        boolean invalid = mode.equals("pair-invalid");
        String first = mode.equals("legacy-named") ? "hazelcastInstance" : "orders";
        var app = new SpringApplication(StarterProbe.Application.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setBannerMode(Banner.Mode.OFF);
        app.addInitializers(context -> {
            var beans = (GenericApplicationContext) context;
            beans.registerBean(first, HazelcastInstance.class, () -> orders, d -> d.setDestroyMethodName(""));
            beans.registerBean("catalog", HazelcastInstance.class, () -> invalid ? orders : catalog, d -> {
                d.setDestroyMethodName("");
                d.setPrimary(mode.equals("legacy-primary"));
            });
            if (invalid) {
                beans.registerBean(MultiClientBindings.class, () -> new MultiClientBindings("orders", List.of(
                        new Binding("orders", first, null, List.of()),
                        new Binding("catalog", "catalog", null, List.of()))));
            }
        });
        try (var context = app.run("--logging.level.root=OFF", "--hazelcast.toolkit.multi-client.enabled=" + invalid)) {
            require(!invalid && !mode.equals("legacy-plain"), "Ambiguous setup accepted");
            require(context.getBeansOfType(HazelcastInstance.class).size() == 2 &&
                    context.getBeansOfType(HazelcastClientRegistry.class).isEmpty(), "Unexpected client wiring");
            var expected = mode.equals("legacy-named") ? orders : catalog;
            var field = HzListenersAutoRegistrar.class.getDeclaredField("hazelcastInstance");
            field.setAccessible(true);
            require(field.get(context.getBean(HzListenersAutoRegistrar.class)) == expected, "Wrong legacy registrar");
            boolean api = System.getProperty("origin.cache-api") != null;
            require(context.containsBean("jCacheManager") == api, "Unexpected manager presence");
            if (api) {
                var manager = context.getBean("jCacheManager");
                require(Class.forName("com.hazelcast.cache.HazelcastCacheManager").getMethod("getHazelcastInstance")
                        .invoke(manager) == expected, "Wrong legacy JCache target");
            }
        } catch (BeanCreationException error) {
            var cause = error.getMostSpecificCause();
            if (invalid && cause instanceof IllegalStateException && cause.getMessage().contains("distinct clients")) return;
            if (mode.equals("legacy-plain") && "hzListenersAutoRegistrar".equals(error.getBeanName())
                    && cause instanceof NoUniqueBeanDefinitionException) return;
            throw error;
        }
    }
}
