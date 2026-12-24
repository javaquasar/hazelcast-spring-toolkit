package io.github.javaquasar.hazelcast.toolkit.spring.cache;

import com.hazelcast.cache.HazelcastCachingProvider;
import com.hazelcast.cache.HazelcastMemberCachingProvider;
import com.hazelcast.client.cache.HazelcastClientCachingProvider;
import com.hazelcast.core.HazelcastInstance;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.HazelcastInstanceModeResolver;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties.Instance.Mode;

import javax.cache.CacheManager;
import javax.cache.spi.CachingProvider;

/**
 * Creates a JCache manager bound to an existing Hazelcast client or member.
 *
 * @since 0.12.0
 */
public final class HazelcastJCacheManagerFactory {

    private HazelcastJCacheManagerFactory() {
    }

    public static CacheManager create(HazelcastInstance hazelcastInstance, Mode configuredMode) {
        CachingProvider cachingProvider = cachingProvider(hazelcastInstance, configuredMode);
        return cachingProvider.getCacheManager(
                cachingProvider.getDefaultURI(),
                cachingProvider.getDefaultClassLoader(),
                HazelcastCachingProvider.propertiesByInstanceItself(hazelcastInstance)
        );
    }

    static CachingProvider cachingProvider(HazelcastInstance hazelcastInstance, Mode configuredMode) {
        Mode actualMode = HazelcastInstanceModeResolver.resolve(hazelcastInstance, configuredMode);
        return switch (actualMode) {
            case CLIENT -> new HazelcastClientCachingProvider();
            case MEMBER -> new HazelcastMemberCachingProvider();
            case NONE -> throw new IllegalStateException(
                    "Cannot create a Hazelcast JCache manager because the supplied HazelcastInstance " +
                    "could not be identified as a client or member"
            );
        };
    }
}
