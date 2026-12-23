package io.github.javaquasar.hazelcast.toolkit.annotation;

import com.hazelcast.topic.ReliableMessageListener;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Registers a Spring bean implementing {@link ReliableMessageListener} on a Hazelcast reliable topic.
 * Hazelcast calls the bean's sequence, loss tolerance and error policy methods directly.
 * Ordering and delivery follow Hazelcast's reliable topic semantics, not an exactly-once guarantee.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface HzReliableTopicListener {

    /** A nonblank literal topic name, trimmed before use. Placeholders and expressions are not supported. */
    String topic();
}
