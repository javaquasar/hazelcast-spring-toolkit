package io.github.javaquasar.hazelcast.toolkit.hazelcast.internal;

import com.hazelcast.config.EvictionConfig;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.MapConfig;
import com.hazelcast.config.MaxSizePolicy;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.MemberMapProperties;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Validated snapshots; each factory invocation builds its own mutable Hazelcast configs. */
public record MemberMapSettings(String name, Integer ttl, Integer idle, Integer size, EvictionPolicy policy) {
    public static final String PREFIX = "hazelcast.toolkit.member.maps";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    public static List<MemberMapSettings> validate(List<MemberMapProperties> maps) {
        var seen = new HashMap<String, Integer>();
        var result = new ArrayList<MemberMapSettings>();
        for (int i = 0; i < maps.size(); i++) {
            var map = maps.get(i);
            String path = PREFIX + "[" + i + "]";
            if (map == null || map.getName() == null || !NAME.matcher(map.getName()).matches()
                    || "default".equals(map.getName())) {
                throw new IllegalArgumentException(path + ".name must be an exact map name other than default");
            }
            Integer first = seen.putIfAbsent(map.getName(), i);
            if (first != null) {
                throw new IllegalArgumentException(path + ".name duplicates " + PREFIX + "[" + first + "].name");
            }
            Integer ttl = map.getTimeToLiveSeconds();
            Integer idle = map.getMaxIdleSeconds();
            var eviction = map.getEviction();
            if (ttl == null && idle == null && eviction == null) {
                throw new IllegalArgumentException(path + " requires at least one expiration or eviction setting");
            }
            if (ttl != null && ttl < 0) {
                throw new IllegalArgumentException(path + ".time-to-live-seconds must be non-negative");
            }
            if (idle != null && (idle < 0 || idle == 1)) {
                throw new IllegalArgumentException(path + ".max-idle-seconds must be 0 or at least 2");
            }
            EvictionPolicy policy = null;
            if (eviction != null) {
                if (eviction.getSize() == null || eviction.getSize() < 1) {
                    throw new IllegalArgumentException(path + ".eviction.size must be positive");
                }
                String value = eviction.getPolicy();
                if (!"LRU".equalsIgnoreCase(value) && !"LFU".equalsIgnoreCase(value)) {
                    throw new IllegalArgumentException(path + ".eviction.policy must be LRU or LFU");
                }
                policy = EvictionPolicy.valueOf(value.toUpperCase(Locale.ROOT));
            }
            result.add(new MemberMapSettings(map.getName(), ttl, idle,
                    eviction == null ? null : eviction.getSize(), policy));
        }
        return List.copyOf(result);
    }

    public MapConfig toConfig() {
        MapConfig config = new MapConfig(name);
        if (ttl != null) config.setTimeToLiveSeconds(ttl);
        if (idle != null) config.setMaxIdleSeconds(idle);
        if (policy != null) {
            config.setEvictionConfig(new EvictionConfig().setMaxSizePolicy(MaxSizePolicy.PER_NODE)
                    .setSize(size).setEvictionPolicy(policy));
        }
        return config;
    }
}
