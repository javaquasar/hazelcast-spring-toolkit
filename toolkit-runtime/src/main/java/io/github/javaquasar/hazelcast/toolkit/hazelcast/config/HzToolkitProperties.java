package io.github.javaquasar.hazelcast.toolkit.hazelcast.config;

import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;

import java.util.List;

/**
 * Configuration properties bound under the {@code hazelcast.toolkit} prefix.
 *
 * <p>Controls toolkit-specific behaviour such as compact serialization scanning,
 * client naming, optional metrics, and Hibernate second-level cache integration.
 *
 * <p>Example {@code application.yml}:
 * <pre>{@code
 * hazelcast:
 *   toolkit:
 *     compact:
 *       base-package: com.example.model
 *     client:
 *       base-name: my-service
 *     metrics:
 *       enabled: true
 *     hibernate:
 *       l2:
 *         enabled: true
 *         extended-config: true
 * }</pre>
 *
 * @since 0.1.0
 */
public class HzToolkitProperties {

    private String clusterName = "";
    private String enterpriseLicenseKey = "";
    private Network network = new Network();
    private Compact compact = new Compact();
    private Instance instance = new Instance();
    private Member member = new Member();
    private Metrics metrics = new Metrics();
    private Client client = new Client();
    private NearCacheProperties nearCache = new NearCacheProperties();
    private Hibernate hibernate = new Hibernate();
    private SpringCache springCache = new SpringCache();
    private Actuator actuator = new Actuator();
    private Health health = new Health();

    /**
     * Shared cluster name used by both client and member modes when configured.
     * Mode-specific legacy properties remain supported as fallbacks.
     */
    public String getClusterName() {
        return clusterName;
    }

    public void setClusterName(String clusterName) {
        this.clusterName = clusterName;
    }

    /**
     * Shared Hazelcast Enterprise license key used by both client and member modes.
     */
    public String getEnterpriseLicenseKey() {
        return enterpriseLicenseKey;
    }

    public void setEnterpriseLicenseKey(String enterpriseLicenseKey) {
        this.enterpriseLicenseKey = enterpriseLicenseKey;
    }

    public Network getNetwork() {
        return network;
    }

    public void setNetwork(Network network) {
        this.network = network;
    }

    /**
     * Connection settings shared by client and member modes
     * ({@code hazelcast.toolkit.network.*}).
     */
    public static class Network {
        private java.util.List<String> seedMembers = new java.util.ArrayList<>();

        public java.util.List<String> getSeedMembers() {
            return seedMembers;
        }

        public void setSeedMembers(java.util.List<String> seedMembers) {
            this.seedMembers = seedMembers;
        }
    }

    public Compact getCompact() {
        return compact;
    }

    public void setCompact(Compact compact) {
        this.compact = compact;
    }

    public Instance getInstance() {
        return instance;
    }

    public void setInstance(Instance instance) {
        this.instance = instance;
    }

    public Member getMember() {
        return member;
    }

    public void setMember(Member member) {
        this.member = member;
    }

    public Metrics getMetrics() {
        return metrics;
    }

    public void setMetrics(Metrics metrics) {
        this.metrics = metrics;
    }

    public Client getClient() {
        return client;
    }

    public void setClient(Client client) {
        this.client = client;
    }

    public NearCacheProperties getNearCache() {
        return nearCache;
    }

    public void setNearCache(NearCacheProperties nearCache) {
        this.nearCache = nearCache;
    }

    public Hibernate getHibernate() {
        return hibernate;
    }

    public void setHibernate(Hibernate hibernate) {
        this.hibernate = hibernate;
    }

    public SpringCache getSpringCache() {
        return springCache;
    }

    public void setSpringCache(SpringCache springCache) {
        this.springCache = springCache;
    }

    public Actuator getActuator() {
        return actuator;
    }

    public void setActuator(Actuator actuator) {
        this.actuator = actuator;
    }

    public Health getHealth() {
        return health;
    }

    public void setHealth(Health health) {
        this.health = health;
    }

    /**
     * Compact serialization scanning settings.
     */
    public static class Compact {
        private String basePackage = "";
        private java.util.List<String> basePackages = new java.util.ArrayList<>();

        public java.util.List<String> getBasePackages() {
            return basePackages;
        }

        public void setBasePackages(java.util.List<String> basePackages) {
            this.basePackages = basePackages;
        }

        public String getBasePackage() {
            return basePackage;
        }

        public void setBasePackage(String basePackage) {
            this.basePackage = basePackage;
        }
    }

    /**
     * Hazelcast instance creation settings ({@code hazelcast.toolkit.instance.*}).
     */
    public static class Instance {

        /**
         * Selects how the starter creates the application {@code HazelcastInstance}.
         *
         * <p>Defaults to {@link Mode#CLIENT} to preserve the original client-first
         * toolkit behavior.
         */
        private Mode mode = Mode.CLIENT;

        public Mode getMode() {
            return mode;
        }

        public void setMode(Mode mode) {
            this.mode = mode;
        }

        public enum Mode {
            /**
             * Default. Creates a Hazelcast client that connects to an external cluster.
             */
            CLIENT,

            /**
             * Creates an embedded Hazelcast member that joins or forms a cluster.
             */
            MEMBER,

            /**
             * Does not create a {@code HazelcastInstance}; the application must provide one.
             */
            NONE
        }
    }

    /**
     * Member-mode settings ({@code hazelcast.toolkit.member.*}).
     */
    public static class Member {
        private String instanceName = "";
        private String clusterName = "dev";
        private boolean liteMember = false;
        private List<MemberMapProperties> maps = List.of();
        private Network network = new Network();

        /** Exact map names on a toolkit-created data member. Empty by default. */
        public List<MemberMapProperties> getMaps() {
            return maps;
        }

        public void setMaps(List<MemberMapProperties> maps) {
            this.maps = maps;
        }

        public String getInstanceName() {
            return instanceName;
        }

        public void setInstanceName(String instanceName) {
            this.instanceName = instanceName;
        }

        public String getClusterName() {
            return clusterName;
        }

        public void setClusterName(String clusterName) {
            this.clusterName = clusterName;
        }

        public boolean isLiteMember() {
            return liteMember;
        }

        public void setLiteMember(boolean liteMember) {
            this.liteMember = liteMember;
        }

        public Network getNetwork() {
            return network;
        }

        public void setNetwork(Network network) {
            this.network = network;
        }

        /**
         * Hazelcast member network settings.
         */
        public static class Network {
            private int port = 5701;
            private boolean portAutoIncrement = true;
            private String publicAddress = "";
            private Join join = new Join();

            public int getPort() {
                return port;
            }

            public void setPort(int port) {
                this.port = port;
            }

            public boolean isPortAutoIncrement() {
                return portAutoIncrement;
            }

            public void setPortAutoIncrement(boolean portAutoIncrement) {
                this.portAutoIncrement = portAutoIncrement;
            }

            public String getPublicAddress() {
                return publicAddress;
            }

            public void setPublicAddress(String publicAddress) {
                this.publicAddress = publicAddress;
            }

            public Join getJoin() {
                return join;
            }

            public void setJoin(Join join) {
                this.join = join;
            }
        }

        /**
         * Minimal member discovery settings.
         */
        public static class Join {
            private boolean autoDetectionEnabled = false;
            private boolean multicastEnabled = false;
            private java.util.List<String> tcpIpMembers = new java.util.ArrayList<>();

            public boolean isAutoDetectionEnabled() {
                return autoDetectionEnabled;
            }

            public void setAutoDetectionEnabled(boolean autoDetectionEnabled) {
                this.autoDetectionEnabled = autoDetectionEnabled;
            }

            public boolean isMulticastEnabled() {
                return multicastEnabled;
            }

            public void setMulticastEnabled(boolean multicastEnabled) {
                this.multicastEnabled = multicastEnabled;
            }

            public java.util.List<String> getTcpIpMembers() {
                return tcpIpMembers;
            }

            public void setTcpIpMembers(java.util.List<String> tcpIpMembers) {
                this.tcpIpMembers = tcpIpMembers;
            }
        }
    }

    /**
     * Metrics REST endpoint settings.
     */
    public static class Metrics {
        private boolean enabled = false;
        private java.util.List<String> nearCacheInclude = java.util.List.of();
        private java.util.List<String> nearCacheExclude = java.util.List.of();
        private DiagnosticEndpoint diagnosticEndpoint = new DiagnosticEndpoint();

        public java.util.List<String> getNearCacheInclude() {
            return nearCacheInclude;
        }

        public void setNearCacheInclude(java.util.List<String> nearCacheInclude) {
            this.nearCacheInclude = nearCacheInclude;
        }

        public java.util.List<String> getNearCacheExclude() {
            return nearCacheExclude;
        }

        public void setNearCacheExclude(java.util.List<String> nearCacheExclude) {
            this.nearCacheExclude = nearCacheExclude;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public DiagnosticEndpoint getDiagnosticEndpoint() {
            return diagnosticEndpoint;
        }

        public void setDiagnosticEndpoint(DiagnosticEndpoint diagnosticEndpoint) {
            this.diagnosticEndpoint = diagnosticEndpoint;
        }

        /**
         * Lightweight diagnostic HTTP endpoint settings.
         *
         * <p>This is intentionally separate from Micrometer metrics publishing.
         * Use it for local inspection and troubleshooting, not as the primary
         * production metrics API.
         */
        public static class DiagnosticEndpoint {
            private boolean enabled = false;

            public boolean isEnabled() {
                return enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }
        }
    }

    /**
     * Health indicator settings ({@code hazelcast.toolkit.health.*}).
     */
    public static class Health {
        private boolean enabled = false;
        private boolean requireDataMember = false;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isRequireDataMember() {
            return requireDataMember;
        }

        public void setRequireDataMember(boolean requireDataMember) {
            this.requireDataMember = requireDataMember;
        }
    }

    /**
     * Client naming and connection strategy. The base name takes precedence
     * over {@link HazelcastClientProperties#getInstanceName()}.
     */
    public static class Client {
        private String baseName = "";
        private ReconnectMode reconnectMode;
        private final ClientRetryProperties retry = new ClientRetryProperties();

        public ReconnectMode getReconnectMode() {
            return reconnectMode;
        }

        public void setReconnectMode(ReconnectMode reconnectMode) {
            this.reconnectMode = reconnectMode;
        }

        public ClientRetryProperties getRetry() {
            return retry;
        }

        public String getBaseName() {
            return baseName;
        }

        public void setBaseName(String baseName) {
            this.baseName = baseName;
        }
    }

    /**
     * Spring Cache abstraction settings ({@code hazelcast.toolkit.spring-cache.*}).
     */
    public static class SpringCache {

        /**
         * Selects which Spring {@code CacheManager} the toolkit auto-configures.
         *
         * <p>Defaults to {@link Mode#JCACHE} to preserve the original public behaviour.
         */
        private Mode mode = Mode.JCACHE;

        public Mode getMode() {
            return mode;
        }

        public void setMode(Mode mode) {
            this.mode = mode;
        }

        public enum Mode {
            /**
             * Default mode. Creates a Hazelcast-backed {@code javax.cache.CacheManager}
             * and exposes it through Spring's {@code JCacheCacheManager}.
             */
            JCACHE,

            /**
             * Creates Spring's native Hazelcast {@code HazelcastCacheManager} around the
             * toolkit-managed {@code HazelcastInstance}. Requires
             * {@code com.hazelcast:hazelcast-spring}.
             */
            NATIVE,

            /**
             * Does not auto-configure a Spring {@code CacheManager}. Applications can
             * provide their own bean.
             */
            NONE
        }
    }

    /**
     * Hibernate second-level cache settings managed by the toolkit.
     *
     * <p>Activate with {@code hazelcast.toolkit.hibernate.l2.enabled=true}.
     */
    public static class Hibernate {
        private L2 l2 = new L2();

        public L2 getL2() {
            return l2;
        }

        public void setL2(L2 l2) {
            this.l2 = l2;
        }

        /**
         * Second-level cache configuration properties ({@code hazelcast.toolkit.hibernate.l2.*}).
         *
         * <p><b>Design philosophy:</b> by default the toolkit is non-intrusive.
         * It enables Hibernate's L2 cache mechanism but deliberately avoids dictating
         * <em>how</em> that cache is wired.  Applications that already manage their own
         * Hibernate cache configuration will not be affected.  Opt into the extended
         * property set only when you want the toolkit to handle the full wiring.
         *
         * <h2>Minimal mode — {@code extended-config=false} (default)</h2>
         * <p>The toolkit sets only what is strictly necessary:
         * <ul>
         *   <li><b>JCACHE mode</b> — sets {@code hibernate.cache.use_second_level_cache=true} only.
         *       All JCache provider and factory-class wiring is left to the application.</li>
         *   <li><b>HAZELCAST_LOCAL / HAZELCAST modes</b> — additionally sets
         *       {@code hibernate.cache.region.factory_class} and the topology-appropriate
         *       Hazelcast Hibernate instance properties.
         *       Both are skipped (with a WARN) if {@code region.factory_class} is already present.</li>
         * </ul>
         * All other Hibernate cache properties ({@code use_query_cache}, {@code generate_statistics},
         * etc.) are untouched — configure them directly via {@code spring.jpa.properties.*}
         * if needed.
         *
         * <h2>Extended configuration mode — {@code extended-config=true}</h2>
         * <p>The toolkit applies the complete non-topology property set using
         * {@code putIfAbsent}, so existing application values take precedence.
         * Topology properties are derived from the live Hazelcast instance and
         * contradictory explicit values fail fast.
         * In JCACHE mode this additionally wires {@code region.factory_class}, the Hazelcast
         * JCache provider, and the {@code CacheManager} instance binding.
         * {@code use-query-cache} and {@code use-statistics} are also applied (both default
         * to {@code false}).
         *
         * <p><b>Migration note:</b> if you relied on {@code enabled=true} alone to configure the
         * full JCACHE path in a previous version of this library, add
         * {@code extended-config=true} to restore that behaviour.
         */
        public static class L2 {

            /**
             * Master switch. Set to {@code true} to activate Hibernate second-level cache
             * auto-configuration.
             */
            private boolean enabled = false;

            /**
             * Selects the Hibernate {@code RegionFactory} implementation.
             * Defaults to {@link RegionFactoryType#JCACHE} — the safest choice when a
             * toolkit-managed {@code CacheManager} is present.
             */
            private RegionFactoryType regionFactory = RegionFactoryType.JCACHE;

            /**
             * When {@code true}, applies the full set of Hibernate cache properties
             * ({@code region.factory_class}, {@code use_query_cache}, {@code generate_statistics},
             * and — for JCACHE mode — the JCache provider and {@code CacheManager} binding).
             *
             * <p>All properties are written with {@code putIfAbsent}: values already present
             * in {@code spring.jpa.properties.*} are never overwritten.
             *
             * <p>Defaults to {@code false} — the toolkit is non-intrusive by default.
             */
            private boolean extendedConfig = false;

            /**
             * Whether Hibernate's query result cache is enabled.
             * Applied only when {@link #isExtendedConfig()} is {@code true}.
             *
             * <p>Defaults to {@code false}. Enable explicitly when query caching is needed.
             */
            private boolean useQueryCache = false;

            /**
             * Whether Hibernate cache statistics are collected.
             * Applied only when {@link #isExtendedConfig()} is {@code true}.
             *
             * <p>Defaults to {@code false} to avoid performance overhead in production.
             */
            private boolean useStatistics = false;

            public boolean isEnabled() {
                return enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }

            public RegionFactoryType getRegionFactory() {
                return regionFactory;
            }

            public void setRegionFactory(RegionFactoryType regionFactory) {
                this.regionFactory = regionFactory;
            }

            public boolean isExtendedConfig() {
                return extendedConfig;
            }

            public void setExtendedConfig(boolean extendedConfig) {
                this.extendedConfig = extendedConfig;
            }

            public boolean isUseQueryCache() {
                return useQueryCache;
            }

            public void setUseQueryCache(boolean useQueryCache) {
                this.useQueryCache = useQueryCache;
            }

            public boolean isUseStatistics() {
                return useStatistics;
            }

            public void setUseStatistics(boolean useStatistics) {
                this.useStatistics = useStatistics;
            }

            /**
             * Selects the Hibernate second-level cache {@code RegionFactory} implementation.
             *
             * <p><b>Which one should I use?</b>
             * <ul>
             *   <li>Start with {@link #JCACHE} — it is the safest default and requires no
             *       extra dependency.</li>
             *   <li>If you need a pure Hazelcast-native cache path (no JCache layer),
             *       use {@link #HAZELCAST_LOCAL} — it is the recommended choice for most
             *       Hazelcast client applications.</li>
             *   <li>Use {@link #HAZELCAST} only when you have a specific requirement for
             *       strong cluster-wide consistency with no near-cache.</li>
             * </ul>
             */
            public enum RegionFactoryType {

                /**
                 * <b>Default — recommended for most applications.</b>
                 *
                 * <p>Uses the toolkit-managed {@code javax.cache.CacheManager} via Hazelcast's
                 * JCache provider.  No extra dependency required beyond the toolkit module itself.
                 *
                 * <p>With {@code extended-config=false} (default): only
                 * {@code hibernate.cache.use_second_level_cache=true} is set — the application
                 * retains full control over JCache wiring.
                 * With {@code extended-config=true}: the toolkit additionally sets
                 * {@code region.factory_class}, the Hazelcast JCache provider, the
                 * {@code CacheManager} binding, {@code use_query_cache}, and
                 * {@code generate_statistics}.
                 */
                JCACHE,

                /**
                 * <b>Recommended native mode for Hazelcast client applications.</b>
                 *
                 * <p>Uses {@code com.hazelcast.hibernate.HazelcastLocalCacheRegionFactory},
                 * which maintains a local near-cache on the client JVM for fast reads while
                 * propagating writes and invalidations through the cluster.  This avoids the
                 * JCache abstraction layer and gives Hibernate direct access to Hazelcast maps.
                 *
                 * <p>Requires {@code com.hazelcast:hazelcast-hibernate} on the classpath.
                 * The toolkit validates this at startup and throws {@link IllegalStateException}
                 * with dependency instructions if the class is not found.
                 */
                HAZELCAST_LOCAL,

                /**
                 * <b>Advanced — full distributed mode without a local near-cache.</b>
                 *
                 * <p>Uses {@code com.hazelcast.hibernate.HazelcastCacheRegionFactory}.
                 * Every cache read and write goes directly to the Hazelcast cluster.
                 * Choose this mode only when strong consistency across all cluster members
                 * is required and the additional network round-trip per cache access is
                 * acceptable.
                 *
                 * <p>Requires {@code com.hazelcast:hazelcast-hibernate} on the classpath.
                 */
                HAZELCAST
            }
        }
    }

    /**
     * Actuator endpoint settings ({@code hazelcast.toolkit.actuator.*}).
     */
    public static class Actuator {

        private final ToolkitEndpoint toolkitEndpoint = new ToolkitEndpoint();
        private NearCacheCheck nearCacheCheck = new NearCacheCheck();

        public ToolkitEndpoint getToolkitEndpoint() {
            return toolkitEndpoint;
        }

        public static class ToolkitEndpoint {
            private boolean enabled;

            public boolean isEnabled() {
                return enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }
        }

        public NearCacheCheck getNearCacheCheck() {
            return nearCacheCheck;
        }

        public void setNearCacheCheck(NearCacheCheck nearCacheCheck) {
            this.nearCacheCheck = nearCacheCheck;
        }

        /**
         * Near-cache health-check endpoint settings
         * ({@code hazelcast.toolkit.actuator.near-cache-check.*}).
         *
         * <p>When enabled, registers a Spring Boot Actuator endpoint at
         * {@code /actuator/hazelcastNearCache} that probes whether the Hazelcast
         * near-cache is hitting correctly and whether L2-cache evictions propagate as
         * near-cache invalidations.
         *
         * <p>Requires {@code spring-boot-actuator} and {@code jakarta.persistence}
         * on the classpath. Both JCache and native ({@code HAZELCAST_LOCAL}) region-factory
         * modes are supported.
         *
         * <p>Example {@code application.yml}:
         * <pre>{@code
         * hazelcast:
         *   toolkit:
         *     actuator:
         *       near-cache-check:
         *         enabled: true
         *         entity-class: com.mycompany.entity.User
         *         entity-id: "42"
         * }</pre>
         *
         * <p><b>Production safety:</b> the check is read-only except for a single
         * targeted {@code Cache.evict()} call on the probe entity. Secure the endpoint
         * via Spring Security and avoid calling it in tight loops.
         */
        public static class NearCacheCheck {

            /**
             * Master switch. Set to {@code true} to register the
             * {@code /actuator/hazelcastNearCache} endpoint.
             */
            private boolean enabled = false;

            /**
             * Fully-qualified class name of a cacheable JPA entity used as the probe
             * (e.g. {@code com.mycompany.entity.User}).
             *
             * <p>The entity must be annotated with Hibernate {@code @Cache} and the row
             * identified by {@link #entityId} must exist in the database.
             * Can be overridden per-request via the {@code entity} query parameter.
             */
            private String entityClass;

            /**
             * Primary-key value of the probe entity, expressed as a {@code String}.
             * The endpoint resolves the JPA metamodel id type and converts this value
             * to that type before probing the entity.
             *
             * <p>Can be overridden per-request via the {@code id} query parameter.
             */
            private String entityId;

            public boolean isEnabled() {
                return enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }

            public String getEntityClass() {
                return entityClass;
            }

            public void setEntityClass(String entityClass) {
                this.entityClass = entityClass;
            }

            public String getEntityId() {
                return entityId;
            }

            public void setEntityId(String entityId) {
                this.entityId = entityId;
            }
        }
    }
}
