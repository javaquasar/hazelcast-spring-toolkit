package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

/** Raw naming arguments for the client factory, before name sanitization. */
public record HazelcastClientNameSettings(String baseName, String explicitInstanceName) {

    public static HazelcastClientNameSettings resolve(HzToolkitProperties toolkit, HazelcastClientProperties client) {
        String baseName = toolkit.getClient().getBaseName();
        String explicitName = baseName == null || baseName.isBlank() ? client.getInstanceName() : null;
        return new HazelcastClientNameSettings(baseName, explicitName);
    }
}
