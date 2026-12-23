package io.github.javaquasar.hazelcast.toolkit.hazelcast.internal;

import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.NearCacheConfig;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.NearCacheProperties;

public final class NearCacheConfigurer {
    private NearCacheConfigurer() {}

    public static void apply(ClientConfig client, NearCacheProperties settings) {
        settings.getMaps().forEach((name, map) -> {
            String path = "hazelcast.toolkit.near-cache.maps[" + name + "]";
            if (NearCacheConfig.DEFAULT_NAME.equals(name) || "*".equals(name)) {
                throw new IllegalArgumentException(path + " is a global fallback; use a specific name or pattern");
            }
            if (name == null || name.isBlank() || !name.equals(name.strip())
                    || name.indexOf('*') != name.lastIndexOf('*')) {
                throw new IllegalArgumentException(path + " requires a non-blank map name with at most one '*'");
            }
            if (map == null) {
                throw new IllegalArgumentException(path + " requires map settings");
            }
            if (map.getTimeToLiveSeconds() < 0) {
                throw new IllegalArgumentException(path + ".time-to-live-seconds must be >= 0");
            }
            if (map.getMaxIdleSeconds() < 0) {
                throw new IllegalArgumentException(path + ".max-idle-seconds must be >= 0");
            }
            var eviction = map.getEviction();
            if (eviction.getSize() <= 0) {
                throw new IllegalArgumentException(path + ".eviction.size must be > 0");
            }
            if (eviction.getPolicy() == null) {
                throw new IllegalArgumentException(path + ".eviction.policy must be LRU, LFU, RANDOM or NONE");
            }
            var nearCache = new NearCacheConfig(name)
                    .setTimeToLiveSeconds(map.getTimeToLiveSeconds())
                    .setMaxIdleSeconds(map.getMaxIdleSeconds())
                    .setInvalidateOnChange(map.isInvalidateOnChange());
            nearCache.getEvictionConfig().setSize(eviction.getSize()).setEvictionPolicy(eviction.getPolicy());
            client.addNearCacheConfig(nearCache);
        });
    }
}
