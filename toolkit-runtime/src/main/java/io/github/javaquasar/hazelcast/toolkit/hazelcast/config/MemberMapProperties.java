package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

/**
 * One member-owned map. Omitted limits keep Hazelcast defaults.
 * An explicit zero disables the corresponding expiration timer.
 *
 * @since 0.36.0
 */
public class MemberMapProperties {
    private String name;
    private Integer timeToLiveSeconds;
    private Integer maxIdleSeconds;
    private Eviction eviction;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Integer getTimeToLiveSeconds() {
        return timeToLiveSeconds;
    }

    public void setTimeToLiveSeconds(Integer timeToLiveSeconds) {
        this.timeToLiveSeconds = timeToLiveSeconds;
    }

    public Integer getMaxIdleSeconds() {
        return maxIdleSeconds;
    }

    public void setMaxIdleSeconds(Integer maxIdleSeconds) {
        this.maxIdleSeconds = maxIdleSeconds;
    }

    public Eviction getEviction() {
        return eviction;
    }

    public void setEviction(Eviction eviction) {
        this.eviction = eviction;
    }

    /** Entry-count eviction, with a PER_NODE size policy. */
    public static class Eviction {
        private Integer size;
        private String policy;

        public Integer getSize() {
            return size;
        }

        public void setSize(Integer size) {
            this.size = size;
        }

        public String getPolicy() {
            return policy;
        }

        public void setPolicy(String policy) {
            this.policy = policy;
        }
    }
}
