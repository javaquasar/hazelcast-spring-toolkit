package upgrade.scanner;

import com.hazelcast.config.CompactSerializationConfig;
import com.hazelcast.config.SerializationConfig;
import com.hazelcast.nio.serialization.compact.CompactSerializer;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compact.CompactClientConfigSupport;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat.CompactClassesScanner;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat.CompactScanResult;

import java.util.Map;
import java.util.Set;

import upgrade.scanner.ScannerTypes.ExplicitValue;
import upgrade.scanner.ScannerTypes.ExplicitValueSerializer;
import upgrade.scanner.ScannerTypes.ReflectiveValue;

public final class ScannerExample {

    private ScannerExample() {
    }

    public static void verify() throws Exception {
        String root = ScannerTypes.class.getPackageName();
        verifyLegacySplit(root);

        ClassScanner scanner = new ReflectionsClassScanner();
        Set<Class<?>> discovered = scanner.findAnnotated(root, HzCompact.class);
        expect(Set.of(ReflectiveValue.class, ExplicitValue.class), discovered, "annotated discovery");

        SerializationConfig serializationConfig = new SerializationConfig();
        new CompactClientConfigSupport(scanner).registerCompactTypes(serializationConfig, root);
        verifyRegistrations(serializationConfig.getCompactSerializationConfig());
    }

    @SuppressWarnings("deprecation")
    private static void verifyLegacySplit(String root) {
        CompactClassesScanner scanner = new CompactClassesScanner();
        CompactScanResult result = scanner.scan(root);
        expect(Set.of(ReflectiveValue.class), scanner.scanCompactSchemas(root), "legacy schema discovery");
        expect(Set.of(ReflectiveValue.class), result.compactClasses(), "legacy reflective classes");
        expect(1, result.serializers().size(), "legacy serializer count");
        CompactSerializer<?> serializer = result.serializers().iterator().next();
        expect(ExplicitValueSerializer.class, serializer.getClass(), "legacy serializer implementation");
        expect(ExplicitValue.class, serializer.getCompactClass(), "legacy serializer value type");
        expect(ExplicitValueSerializer.TYPE_NAME, serializer.getTypeName(), "legacy serializer type name");
    }

    private static void verifyRegistrations(CompactSerializationConfig compact) throws Exception {
        // Fixture-only inspection: Hazelcast 5.7 has no public lookup for registered type owners.
        var field = CompactSerializationConfig.class.getDeclaredField("typeNameToRegistration");
        field.setAccessible(true);
        Map<?, ?> registrations = (Map<?, ?>) field.get(compact);
        String reflectiveName = ReflectiveValue.class.getName();
        String explicitName = ExplicitValueSerializer.TYPE_NAME;
        expect(Set.of(reflectiveName, explicitName), registrations.keySet(), "registered Compact type names");
        expect(ReflectiveValue.class, registeredClass(registrations.get(reflectiveName)), "reflective registration");
        expect(ExplicitValue.class, registeredClass(registrations.get(explicitName)), "explicit registration");
    }

    private static Object registeredClass(Object registration) throws ReflectiveOperationException {
        return registration.getClass().getField("element1").get(registration);
    }

    private static void expect(Object expected, Object actual, String subject) {
        if (!expected.equals(actual)) {
            throw new AssertionError(subject + ": expected " + expected + ", got " + actual);
        }
    }
}
