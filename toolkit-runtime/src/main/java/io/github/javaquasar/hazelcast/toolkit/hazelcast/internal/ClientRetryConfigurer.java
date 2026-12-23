package io.github.javaquasar.hazelcast.toolkit.hazelcast.internal;

import com.hazelcast.client.config.ClientConfig;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.config.HzToolkitProperties;

/** Applies only explicit client settings, leaving retry scheduling to Hazelcast. */
public final class ClientRetryConfigurer {
    private static final String PREFIX = "hazelcast.toolkit.client.retry.";

    private ClientRetryConfigurer() {
    }

    public static void apply(ClientConfig config, HzToolkitProperties.Client client) {
        var strategy = config.getConnectionStrategyConfig();
        if (client.getReconnectMode() != null) {
            strategy.setReconnectMode(client.getReconnectMode());
        }

        var retry = strategy.getConnectionRetryConfig();
        var settings = client.getRetry();
        Long timeout = settings.getClusterConnectTimeoutMillis();
        if (timeout != null) {
            if (timeout < -1) {
                throw new IllegalArgumentException(PREFIX + "cluster-connect-timeout-millis must be >= -1");
            }
            retry.setClusterConnectTimeoutMillis(timeout);
        }
        Integer initial = settings.getInitialBackoffMillis();
        Integer max = settings.getMaxBackoffMillis();
        if (initial != null) {
            if (initial < 0) {
                throw new IllegalArgumentException(PREFIX + "initial-backoff-millis must be >= 0");
            }
            retry.setInitialBackoffMillis(initial);
        }
        if (max != null) {
            if (max < 0) {
                throw new IllegalArgumentException(PREFIX + "max-backoff-millis must be >= 0");
            }
            retry.setMaxBackoffMillis(max);
        }
        if ((initial != null || max != null) && retry.getMaxBackoffMillis() < retry.getInitialBackoffMillis()) {
            throw new IllegalArgumentException(PREFIX + "max-backoff-millis must be >= "
                    + PREFIX + "initial-backoff-millis (including Hazelcast defaults)");
        }
        Double multiplier = settings.getMultiplier();
        if (multiplier != null) {
            if (!Double.isFinite(multiplier) || multiplier < 1) {
                throw new IllegalArgumentException(PREFIX + "multiplier must be finite and >= 1");
            }
            retry.setMultiplier(multiplier);
        }
        Double jitter = settings.getJitter();
        if (jitter != null) {
            if (!Double.isFinite(jitter) || jitter < 0 || jitter > 1) {
                throw new IllegalArgumentException(PREFIX + "jitter must be in [0, 1]");
            }
            retry.setJitter(jitter);
        }
    }
}
