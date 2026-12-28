package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.annotation.ElementType;

/** Includes the optional companions, not just the client factory. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ConditionalOnProperty(prefix = "hazelcast.toolkit.multi-client", name = "enabled",
        havingValue = "false", matchIfMissing = true)
@interface SingleClient {
}
