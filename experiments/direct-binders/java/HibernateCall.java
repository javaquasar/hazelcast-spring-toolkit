package direct;

import io.github.javaquasar.hazelcast.toolkit.metrics.spring.HibernateL2MetricsBinder;

final class HibernateCall {
    static HibernateL2MetricsBinder create(Object sessionFactory) {
        return new HibernateL2MetricsBinder(sessionFactory, requiredInput());
    }

    // Let javac infer the input type from the public constructor, not from an import.
    private static <T> T requiredInput() {
        throw new UnsupportedOperationException("Compile-only caller");
    }
}
