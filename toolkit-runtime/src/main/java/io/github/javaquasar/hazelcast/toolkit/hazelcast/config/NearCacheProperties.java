package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

import com.hazelcast.config.EvictionConfig;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.NearCacheConfig;

import java.util.LinkedHashMap;
import java.util.Map;

/** Opt-in client IMap settings bound under {@code hazelcast.toolkit.near-cache}. */
public class NearCacheProperties {
    private boolean enabled;
    private final Map<String, MapSettings> maps = new LinkedHashMap<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** Exact names and single-wildcard patterns, using Hazelcast's client matcher. */
    public Map<String, MapSettings> getMaps() {
        return maps;
    }

    public static class MapSettings {
        private int timeToLiveSeconds = NearCacheConfig.DEFAULT_TTL_SECONDS;
        private int maxIdleSeconds = NearCacheConfig.DEFAULT_MAX_IDLE_SECONDS;
        private boolean invalidateOnChange = NearCacheConfig.DEFAULT_INVALIDATE_ON_CHANGE;
        private final Eviction eviction = new Eviction();

        /** Absolute lifetime in seconds. Zero disables TTL expiry. */
        public int getTimeToLiveSeconds() {
            return timeToLiveSeconds;
        }

        public void setTimeToLiveSeconds(int timeToLiveSeconds) {
            this.timeToLiveSeconds = timeToLiveSeconds;
        }

        /** Idle lifetime in seconds. Zero disables idle expiry. */
        public int getMaxIdleSeconds() {
            return maxIdleSeconds;
        }

        public void setMaxIdleSeconds(int maxIdleSeconds) {
            this.maxIdleSeconds = maxIdleSeconds;
        }

        public boolean isInvalidateOnChange() {
            return invalidateOnChange;
        }

        public void setInvalidateOnChange(boolean invalidateOnChange) {
            this.invalidateOnChange = invalidateOnChange;
        }

        public Eviction getEviction() {
            return eviction;
        }
    }

    public static class Eviction {
        private int size = EvictionConfig.DEFAULT_MAX_ENTRY_COUNT;
        private EvictionPolicy policy = EvictionPolicy.LRU;

        /** Positive entry count per client and map. */
        public int getSize() {
            return size;
        }

        public void setSize(int size) {
            this.size = size;
        }

        public EvictionPolicy getPolicy() {
            return policy;
        }

        public void setPolicy(EvictionPolicy policy) {
            this.policy = policy;
        }
    }
}
