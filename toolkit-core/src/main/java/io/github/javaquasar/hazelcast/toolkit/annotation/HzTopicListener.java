package io.github.javaquasar.hazelcast.toolkit.annotation;

import com.hazelcast.topic.MessageListener;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Registers a Spring bean implementing {@link MessageListener} on a Hazelcast topic.
 * Delivery, ordering and callback failures follow Hazelcast's topic configuration;
 * registration does not provide exactly-once delivery.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface HzTopicListener {

    /** A nonblank literal topic name, trimmed before use. Placeholders and expressions are not supported. */
    String topic();
}
