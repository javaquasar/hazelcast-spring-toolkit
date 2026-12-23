package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

/** Optional overrides for Hazelcast's initial connection and reconnection policy. */
public class ClientRetryProperties {
    private Long clusterConnectTimeoutMillis;
    private Integer initialBackoffMillis;
    private Integer maxBackoffMillis;
    private Double multiplier;
    private Double jitter;

    public Long getClusterConnectTimeoutMillis() {
        return clusterConnectTimeoutMillis;
    }

    public void setClusterConnectTimeoutMillis(Long clusterConnectTimeoutMillis) {
        this.clusterConnectTimeoutMillis = clusterConnectTimeoutMillis;
    }

    public Integer getInitialBackoffMillis() {
        return initialBackoffMillis;
    }

    public void setInitialBackoffMillis(Integer initialBackoffMillis) {
        this.initialBackoffMillis = initialBackoffMillis;
    }

    public Integer getMaxBackoffMillis() {
        return maxBackoffMillis;
    }

    public void setMaxBackoffMillis(Integer maxBackoffMillis) {
        this.maxBackoffMillis = maxBackoffMillis;
    }

    public Double getMultiplier() {
        return multiplier;
    }

    public void setMultiplier(Double multiplier) {
        this.multiplier = multiplier;
    }

    public Double getJitter() {
        return jitter;
    }

    public void setJitter(Double jitter) {
        this.jitter = jitter;
    }
}
