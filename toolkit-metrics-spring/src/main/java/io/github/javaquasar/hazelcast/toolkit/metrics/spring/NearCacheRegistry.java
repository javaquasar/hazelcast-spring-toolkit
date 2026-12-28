package io.github.javaquasar.hazelcast.toolkit.metrics.spring;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** Registry identity and ownership shared by both Near Cache binder types. */
final class NearCacheRegistry extends WeakReference<MeterRegistry> {
    private static final List<NearCacheRegistry> REGISTRIES = new ArrayList<>();
    private static final ThreadLocal<Set<Meter>> ADDITIONS = new ThreadLocal<>();

    private final Set<String> aliases = new HashSet<>();
    private int legacyBindings;

    private NearCacheRegistry(MeterRegistry registry) {
        super(registry);
        // Install once per registry, never capture a binder, registry or client.
        registry.config().onMeterAdded(meter -> {
            Set<Meter> additions = ADDITIONS.get();
            if (additions != null) {
                additions.add(meter);
            }
        });
    }

    static synchronized NearCacheRegistry reserve(MeterRegistry registry, String alias) {
        REGISTRIES.removeIf(entry -> entry.refersTo(null));
        for (var entry : REGISTRIES) {
            if (entry.refersTo(registry)) {
                entry.acquire(alias);
                return entry;
            }
        }
        var entry = new NearCacheRegistry(registry);
        entry.acquire(alias);
        REGISTRIES.add(entry);
        return entry;
    }

    private synchronized void acquire(String alias) {
        if (alias == null && !aliases.isEmpty() || alias != null && legacyBindings != 0) {
            throw new IllegalStateException("Cannot mix tagged and untagged Near Cache bindings in one registry");
        }
        if (alias == null) {
            legacyBindings++;
        } else if (!aliases.add(alias)) {
            throw new IllegalStateException("Duplicate Near Cache client alias in this registry: " + alias);
        }
    }

    synchronized void release(String alias) {
        if (alias == null) {
            legacyBindings--;
        } else {
            aliases.remove(alias);
        }
    }

    // register() can return an incumbent, including one installed by another callback
    // since the previous instrument. Only claim the exact meter added by this call.
    static Meter registerNew(MeterRegistry registry, Supplier<Meter> register) {
        synchronized (registry) {
            return trackAddition(register);
        }
    }

    private static Meter trackAddition(Supplier<Meter> register) {
        Set<Meter> outer = ADDITIONS.get();
        Set<Meter> additions = Collections.newSetFromMap(new IdentityHashMap<>());
        ADDITIONS.set(additions);
        try {
            Meter meter = register.get();
            return additions.contains(meter) ? meter : null;
        } finally {
            if (outer == null) {
                ADDITIONS.remove();
            } else {
                ADDITIONS.set(outer);
            }
        }
    }

    static void removeIfOwned(MeterRegistry registry, Meter owned) {
        // Serialize with both binder types, including rollback and dynamic discovery.
        // Micrometer itself does not take this monitor or offer compare-and-remove.
        synchronized (registry) {
            registry.forEachMeter(current -> {
                if (current == owned) {
                    registry.remove(owned);
                }
            });
        }
    }
}
