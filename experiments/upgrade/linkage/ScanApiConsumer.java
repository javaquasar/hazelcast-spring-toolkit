import io.github.javaquasar.hazelcast.toolkit.scan.api.ClassScanner;

public final class ScanApiConsumer {
    public static void main(String[] args) throws Exception {
        FluentProbe.run(args, ClassScanner.class);
    }
}
