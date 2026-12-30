package upgrade.callers;

import com.hazelcast.config.SerializationConfig;
import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compact.CompactClientConfigSupport;
import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.ReflectionsClassScanner;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat.CompactClassesScanner;
import io.github.javaquasar.hazelcast.toolkit.scan.reflections.compat.CompactScanResult;
import org.reflections.Reflections;
import upgrade.scanner.ScannerExample;
import upgrade.scanner.ScannerTypes;

import java.util.List;

@SuppressWarnings("deprecation")
public final class ScannerCaller {
    public static void main(String[] args) throws Exception {
        var evidence = new Evidence(args, ScannerCaller.class);
        for (Class<?> type : List.of(ScannerExample.class, ScannerTypes.ReflectiveValue.class,
                ScannerTypes.ExplicitValue.class, ScannerTypes.ExplicitValueSerializer.class, HzCompact.class,
                ClassScanner.class, ReflectionsClassScanner.class, CompactClassesScanner.class,
                CompactScanResult.class, CompactClientConfigSupport.class, SerializationConfig.class,
                Reflections.class)) {
            evidence.origin(type);
        }
        ScannerExample.verify();
        evidence.put("scanner.legacySplit", "verified");
        evidence.put("scanner.annotatedDiscovery", "verified");
        evidence.put("scanner.registrations", "verified");
        evidence.write(args);
    }
}
