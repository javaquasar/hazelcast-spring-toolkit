package sample.outage;

import com.hazelcast.config.NearCacheConfig;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sample.books.BoundedBookRead;
import sample.books.TenantRead;
import sample.catalog.TenantKey;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StrictReadFreshnessTest {
    @Test
    @Timeout(85)
    void strictRouteStaysFreshAcrossTwoOutagesAndFailsClosedWhenIsolated() throws Exception {
        assertThat(StrictReadScenario.run())
                .isEqualTo("cycles=2 isolated=true strict=verified reinsert=verified offline=verified fallback=0");
    }

    @Test
    void rejectsExactRuleAddedByCustomizer() {
        assertThatThrownBy(() -> StrictReadScenario.strictConfig("unused",
                config -> config.addNearCacheConfig(new NearCacheConfig(BoundedBookRead.MAP))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(BoundedBookRead.MAP);
    }

    @Test
    void rejectsMatchingWildcardAddedByCustomizer() {
        assertThatThrownBy(() -> StrictReadScenario.strictConfig("unused",
                config -> config.addNearCacheConfig(new NearCacheConfig("book-*"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("book-*");
    }

    @Test
    @SuppressWarnings("unchecked")
    void freshWriterDoesNotMaskStaleOrCrossTenantServiceResults() throws Exception {
        String update = TenantKey.of("tenant-a", "one");
        String deletion = TenantKey.of("tenant-a", "two");
        String neighbor = TenantKey.of("tenant-b", "one");
        var fresh = Map.of(update, "revised", neighbor, "other tenant");
        IMap<String, String> member = mock(IMap.class);
        IMap<String, String> writer = mock(IMap.class);
        when(member.get(anyString())).thenAnswer(call -> fresh.get(call.getArgument(0)));
        when(writer.get(anyString())).thenAnswer(call -> fresh.get(call.getArgument(0)));
        var cachedClient = mock(HazelcastInstance.class);
        IMap<String, Object> cached = mock(IMap.class);
        when(cachedClient.<String, Object>getMap(BoundedBookRead.MAP)).thenReturn(cached);
        var pool = BoundedBookRead.newExecutor(1, 1);
        try {
            var service = new TenantRead(new BoundedBookRead(cachedClient, pool, 1));
            wrongRoute(service, member, writer, cached, fresh, update, "original", "update");
            wrongRoute(service, member, writer, cached, fresh, deletion, "removed", "deletion");
            wrongRoute(service, member, writer, cached, fresh, neighbor, "revised", "neighbor");
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, SECONDS)).isTrue();
        }
    }

    private static void wrongRoute(TenantRead service, IMap<String, String> member, IMap<String, String> writer,
                                   IMap<String, Object> cached, Map<String, String> fresh, String key,
                                   String stale, String label) {
        when(cached.getAsync(anyString())).thenAnswer(call -> {
            String requested = call.getArgument(0);
            return CompletableFuture.completedFuture(key.equals(requested) ? stale : fresh.get(requested));
        });
        assertThatThrownBy(() -> StrictReadScenario.verify("fault", service, member, writer,
                "revised", null, "other tenant"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("fault strict " + label);
    }
}
