package io.github.javaquasar.hazelcast.toolkit.hazelcast.compact;

import com.hazelcast.config.CompactSerializationConfig;
import com.hazelcast.config.InvalidConfigurationException;
import com.hazelcast.config.SerializationConfig;
import com.hazelcast.nio.serialization.compact.CompactReader;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import com.hazelcast.nio.serialization.compact.CompactWriter;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compacttest.TestHzCompactEntity;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compacttest.TestHzCompactExplicitEntity;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compactinvalid.broken.TestHzCompactBrokenSerializerEntity;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compactinvalid.mismatch.TestHzCompactMismatchedSerializerEntity;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompactClientConfigSupportTest {

    @Test
    void preexistingRegistrationConflictLeavesTheOriginalConfigUntouched() throws Exception {
        var config = new SerializationConfig();
        var original = config.getCompactSerializationConfig().addSerializer(new CollisionSerializer());
        var support = scanning(TestHzCompactExplicitEntity.class, TestHzCompactEntity.class);
        var error = assertThrows(InvalidConfigurationException.class, () -> support.registerCompactTypes(config, "test"));
        assertTrue(error.getMessage().contains(Collision.class.getName()), error::getMessage);
        assertTrue(error.getMessage().contains(TestHzCompactEntity.class.getName()), error::getMessage);
        assertEquals(Set.of(Collision.class), registeredCompactClasses(original).keySet());
        assertEquals(original, config.getCompactSerializationConfig());
    }

    @Test
    void mergesRootsInOrderAndResolvesOverlappingClassesOnlyOnce() throws Exception {
        var scanned = new ArrayList<String>();
        var resolved = new ArrayList<Class<?>>();
        var scanner = new ReflectionsClassScanner() {
            @Override
            public Set<Class<?>> findAnnotated(String root, Class<? extends Annotation> annotation) {
                scanned.add(root);
                return root.equals("legacy") ? Set.of(TestHzCompactExplicitEntity.class)
                        : Set.of(TestHzCompactExplicitEntity.class, TestHzCompactEntity.class);
            }
        };
        var support = new CompactClientConfigSupport(scanner,
                List.of(" extra ", "extra", "legacy", " ", "extra.nested"), type -> {
                    resolved.add(type);
                    return null;
                });
        var config = new SerializationConfig();
        support.registerCompactTypes(config, " legacy ");
        assertEquals(List.of("legacy", "extra", "extra.nested"), scanned);
        assertEquals(1, resolved.size());
        assertEquals(Set.of(TestHzCompactExplicitEntity.class, TestHzCompactEntity.class),
                registeredCompactClasses(config.getCompactSerializationConfig()).keySet());
    }

    @Test
    void reportsBothTypesBeforeRegisteringAnExplicitReflectiveCollision() {
        var config = new SerializationConfig();
        var failure = assertThrows(IllegalStateException.class, () ->
                scanning(Collision.class, TestHzCompactEntity.class).registerCompactTypes(config, "test"));
        assertTrue(failure.getMessage().contains(Collision.class.getName()));
        assertTrue(failure.getMessage().contains(TestHzCompactEntity.class.getName()));
        assertEquals(new CompactSerializationConfig(), config.getCompactSerializationConfig());
    }

    @Test
    void nullCompactClassNamesSerializerAndAnnotatedType() {
        var failure = assertThrows(IllegalStateException.class, () ->
                scanning(NullType.class).registerCompactTypes(new SerializationConfig(), "test"));
        assertTrue(failure.getMessage().contains(NullType.class.getName()));
        assertTrue(failure.getMessage().contains(NullSerializer.class.getName()));
        assertTrue(failure.getMessage().contains("returns null"));
    }

    private static CompactClientConfigSupport scanning(Class<?>... types) {
        return new CompactClientConfigSupport(new ReflectionsClassScanner() {
            @Override
            public Set<Class<?>> findAnnotated(String root, Class<? extends Annotation> annotation) {
                return Set.of(types);
            }
        });
    }

    @HzCompact(serializer = CollisionSerializer.class)
    static class Collision {}

    static class CollisionSerializer implements CompactSerializer<Collision> {
        public Collision read(CompactReader reader) { throw new UnsupportedOperationException(); }
        public void write(CompactWriter writer, Collision value) { throw new UnsupportedOperationException(); }
        public String getTypeName() { return TestHzCompactEntity.class.getName(); }
        public Class<Collision> getCompactClass() { return Collision.class; }
    }

    @HzCompact(serializer = NullSerializer.class)
    static class NullType {}

    static class NullSerializer extends CollisionSerializer {
        public Class<Collision> getCompactClass() { return null; }
    }

    @Test
    void registersReflectiveCompactClassesAndExplicitSerializers() throws Exception {
        SerializationConfig serializationConfig = new SerializationConfig();

        new CompactClientConfigSupport(new ReflectionsClassScanner())
                .registerCompactTypes(serializationConfig, "io.github.javaquasar.hazelcast.toolkit.hazelcast.compacttest");

        CompactSerializationConfig compactConfig = serializationConfig.getCompactSerializationConfig();
        Map<Class<?>, ?> registeredTypes = registeredCompactClasses(compactConfig);

        assertEquals(2, registeredTypes.size());
        assertTrue(registeredTypes.containsKey(TestHzCompactEntity.class));
        assertTrue(registeredTypes.containsKey(TestHzCompactExplicitEntity.class));
    }

    @Test
    void failsWhenExplicitSerializerHasNoNoArgsConstructor() {
        SerializationConfig serializationConfig = new SerializationConfig();

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> new CompactClientConfigSupport(new ReflectionsClassScanner())
                        .registerCompactTypes(
                                serializationConfig,
                                TestHzCompactBrokenSerializerEntity.class.getPackageName()
                        )
        );

        assertTrue(ex.getMessage().contains("Failed to instantiate CompactSerializer"));
        assertTrue(ex.getMessage().contains("Make sure it has a no-args constructor."));
    }

    @Test
    void failsWhenExplicitSerializerReturnsDifferentCompactClass() {
        SerializationConfig serializationConfig = new SerializationConfig();

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> new CompactClientConfigSupport(new ReflectionsClassScanner())
                        .registerCompactTypes(
                                serializationConfig,
                                TestHzCompactMismatchedSerializerEntity.class.getPackageName()
                        )
        );

        assertTrue(ex.getMessage().contains("is declared on"));
        assertTrue(ex.getMessage().contains("but getCompactClass() returns"));
    }

    @SuppressWarnings("unchecked")
    private Map<Class<?>, ?> registeredCompactClasses(CompactSerializationConfig compactConfig) throws Exception {
        Field field = CompactSerializationConfig.class.getDeclaredField("classToRegistration");
        field.setAccessible(true);
        return (Map<Class<?>, ?>) field.get(compactConfig);
    }
}
