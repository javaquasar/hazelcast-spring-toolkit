import io.github.javaquasar.hazelcast.toolkit.annotation.HzCompact;

public final class CoreConsumer {
    public static void main(String[] args) throws Exception {
        FluentProbe.run(args, HzCompact.class);
    }
}
