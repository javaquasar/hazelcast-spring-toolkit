package io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient;

import com.hazelcast.cache.HazelcastCacheManager;
import com.hazelcast.core.HazelcastInstance;
import org.springframework.beans.factory.ListableBeanFactory;

import javax.cache.CacheManager;
import java.util.Set;
import java.util.stream.Collectors;

/** Kept out of the core registry's signatures when the API is excluded. */
final class JCacheBindings {
    static void validateNames(ListableBeanFactory beans, MultiClientBindings plan) {
        var names = plan.bindings().stream().map(MultiClientBindings.Binding::managerBean)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        if (!Set.of(beans.getBeanNamesForType(CacheManager.class)).equals(names)) {
            throw new IllegalStateException("Bind every JCache manager explicitly by canonical name");
        }
    }

    static void validateManager(Object manager, HazelcastInstance client) {
        if (!(manager instanceof HazelcastCacheManager hz) || hz.isClosed() || hz.getHazelcastInstance() != client) {
            throw new IllegalStateException("JCache manager must belong to its bound client and be open");
        }
    }

    static void validateWrappers(ListableBeanFactory beans, java.util.Collection<HazelcastClientRegistry.Slot> slots) {
        var wrappers = beans.getBeansOfType(org.springframework.cache.CacheManager.class);
        if (wrappers.size() != 2 || !slots.stream().allMatch(slot -> wrappers.values().stream().anyMatch(wrapper ->
                wrapper instanceof org.springframework.cache.jcache.JCacheCacheManager spring &&
                        spring.getCacheManager() == slot.manager))) {
            throw new IllegalStateException("Expected one Spring JCache wrapper per bound manager");
        }
    }
}
