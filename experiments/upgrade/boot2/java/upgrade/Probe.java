package upgrade;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.spring.cache.HazelcastCacheManager;
import io.github.javaquasar.hazelcast.toolkit.example.boot2.ExampleSpringBoot2Application;
import org.springframework.boot.WebApplicationType;

import javax.cache.CacheManager;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static upgrade.ProbeSupport.assertCacheOwner;
import static upgrade.ProbeSupport.wins;

public final class Probe {
    private Probe() {
    }

    public static Map<String, String> run() throws Exception {
        return run(null);
    }

    static Map<String, String> run(ProbeSupport.Direct direct) throws Exception {
        var app = ProbeSupport.application(ExampleSpringBoot2Application.class, WebApplicationType.NONE);
        app.setAdditionalProfiles("legacy-native-cache");
        try (var fixture = new ProbeSupport.Fixture(); var shutdown = new ProbeSupport.ShutdownChecks();
             var context = app.run(fixture.clientArguments())) {
            var springCache = context.getBean(org.springframework.cache.CacheManager.class);
            shutdown.ownedInstance = context.getBean(HazelcastInstance.class);
            shutdown.cache = context.getBean(CacheManager.class);
            if (!(springCache instanceof HazelcastCacheManager nativeCache)) {
                throw new AssertionError("NATIVE_MANAGER_REQUIRED");
            }

            var environment = context.getEnvironment();
            assertThat(environment.getActiveProfiles()).containsExactly("legacy-native-cache");
            if (!wins(environment, ExampleSpringBoot2Application.class, "hazelcast.toolkit.spring-cache.mode",
                    "native", "application-legacy-native-cache.yml")) {
                throw new AssertionError("NATIVE_PROFILE_REQUIRED");
            }
            assertThat(nativeCache.getHazelcastInstance()).isSameAs(shutdown.ownedInstance);
            assertCacheOwner(shutdown.cache, shutdown.ownedInstance);

            String key = UUID.randomUUID().toString();
            var cache = nativeCache.getCache("upgrade-native");
            assertThat(cache).isNotNull();
            cache.put(key, "native-value");
            assertThat(fixture.member.getMap("upgrade-native").get(key)).isEqualTo("native-value");
            if (direct != null) {
                assertThat(org.slf4j.LoggerFactory.getILoggerFactory())
                        .isInstanceOf(ch.qos.logback.classic.LoggerContext.class);
                fixture.exercise(direct, shutdown.ownedInstance);
            }
        }
        return Map.of("profile", "legacy-native-cache", "springCache", "native",
                "jcacheOwner", "client", "memberMap", "written", "shutdown", "verified");
    }
}
