package io.github.javaquasar.hazelcast.toolkit.hazelcast.compact;

import com.hazelcast.config.CompactSerializationConfig;
import com.hazelcast.config.InvalidConfigurationException;
import com.hazelcast.config.SerializationConfig;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Applies {@code @HzCompact} scanning results to Hazelcast compact serialization config.
 */
public class CompactClientConfigSupport {

    private static final Logger log = LoggerFactory.getLogger(CompactClientConfigSupport.class);

    private final ClassScanner classScanner;
    private final List<String> additionalPackages;
    private final SerializerResolver resolver;

    @FunctionalInterface
    public interface SerializerResolver {
        /** Return the managed serializer, or null to use its no-argument constructor. */
        CompactSerializer<?> resolve(Class<? extends CompactSerializer<?>> serializerClass);
    }

    public CompactClientConfigSupport(ClassScanner classScanner) {
        this(classScanner, List.of());
    }

    public CompactClientConfigSupport(ClassScanner classScanner, List<String> additionalPackages) {
        this(classScanner, additionalPackages, type -> null);
    }

    public CompactClientConfigSupport(ClassScanner classScanner, List<String> additionalPackages,
                                      SerializerResolver resolver) {
        this.classScanner = classScanner;
        this.additionalPackages = additionalPackages == null ? List.of()
                : additionalPackages.stream().filter(root -> root != null && !root.isBlank()).map(String::strip).toList();
        this.resolver = resolver;
    }

    public void registerCompactTypes(SerializationConfig serializationConfig, String compactBasePackage) {
        var roots = new LinkedHashSet<String>();
        if (compactBasePackage != null && !compactBasePackage.isBlank()) {
            roots.add(compactBasePackage.strip());
        }
        roots.addAll(additionalPackages);
        if (roots.isEmpty()) {
            return;
        }

        var discovered = new LinkedHashSet<Class<?>>();
        for (String root : roots) {
            classScanner.findAnnotated(root, HzCompact.class).stream()
                    .sorted(Comparator.comparing(Class::getName)).forEach(discovered::add);
        }

        if (discovered.isEmpty()) {
            return;
        }
        var compactClasses = new ArrayList<Class<?>>();
        var serializers = new ArrayList<CompactSerializer<?>>();
        var owners = new HashMap<String, Class<?>>();

        for (Class<?> compactClass : discovered) {
            HzCompact annotation = compactClass.getAnnotation(HzCompact.class);
            Class<? extends CompactSerializer<?>> serializerClass = annotation.serializer();
            String typeName;
            if (HzCompact.NoopCompactSerializer.class.equals(serializerClass)) {
                compactClasses.add(compactClass);
                typeName = compactClass.getName();
            } else {
                CompactSerializer<?> serializer = resolver.resolve(serializerClass);
                if (serializer == null) {
                    serializer = instantiate(serializerClass);
                }
                validateSerializer(serializerClass, serializer, compactClass);
                typeName = serializer.getTypeName();
                if (typeName == null || typeName.isBlank()) {
                    throw new IllegalStateException("Missing Compact type name for " + compactClass.getName()
                            + " from " + serializerClass.getName());
                }
                serializers.add(serializer);
            }
            Class<?> previous = owners.putIfAbsent(typeName, compactClass);
            if (previous != null) {
                throw new IllegalStateException("Duplicate Compact type name '" + typeName + "' for "
                        + previous.getName() + " and " + compactClass.getName());
            }
        }

        // Hazelcast also checks registrations supplied before scanning. Commit the batch only on success.
        var original = serializationConfig.getCompactSerializationConfig();
        var compact = new CompactSerializationConfig(original);
        try {
            serializers.forEach(compact::addSerializer);
            compactClasses.forEach(compact::addClass);
        } catch (InvalidConfigurationException conflict) {
            throw describeExistingConflict(original, owners, conflict);
        }
        serializationConfig.setCompactSerializationConfig(compact);

        log.info(
                "Registered {} @HzCompact types from basePackages={} (serializers={}, reflectiveClasses={})",
                serializers.size() + compactClasses.size(),
                roots,
                serializers.size(),
                compactClasses.size()
        );
    }

    // Hazelcast 5.7 has no public query for existing type owners. Only enrich a native error;
    // keep the original failure if module boundaries or a different version prevent inspection.
    private static InvalidConfigurationException describeExistingConflict(
            CompactSerializationConfig original, Map<String, Class<?>> owners, InvalidConfigurationException cause) {
        try {
            var field = CompactSerializationConfig.class.getDeclaredField("typeNameToRegistration");
            if (field.trySetAccessible() && field.get(original) instanceof Map<?, ?> existing) {
                for (var entry : owners.entrySet()) {
                    Object registration = existing.get(entry.getKey());
                    if (registration != null && registration.getClass().getField("element1").get(registration)
                            instanceof Class<?> previous) {
                        return new InvalidConfigurationException("Duplicate Compact type name '" + entry.getKey()
                                + "' for " + previous.getName() + " and " + entry.getValue().getName(), cause);
                    }
                }
            }
        } catch (ReflectiveOperationException | SecurityException ignored) {
            return cause;
        }
        return cause;
    }

    private static CompactSerializer<?> instantiate(Class<? extends CompactSerializer<?>> serializerClass) {
        try {
            Constructor<? extends CompactSerializer<?>> ctor = serializerClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to instantiate CompactSerializer: " + serializerClass.getName()
                            + ". Make sure it has a no-args constructor.",
                    e
            );
        }
    }

    private static void validateSerializer(Class<? extends CompactSerializer<?>> serializerClass,
                                           CompactSerializer<?> serializer,
                                           Class<?> compactClass) {
        Class<?> actual = serializer.getCompactClass();
        if (!compactClass.equals(actual)) {
            throw new IllegalStateException(
                    "CompactSerializer " + serializerClass.getName()
                            + " is declared on " + compactClass.getName()
                            + " but getCompactClass() returns " + (actual == null ? "null" : actual.getName())
            );
        }
    }
}
