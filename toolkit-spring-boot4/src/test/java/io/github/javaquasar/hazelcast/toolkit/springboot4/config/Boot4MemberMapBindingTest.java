package io.github.javaquasar.hazelcast.toolkit.springboot4.config;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.core.Hazelcast;
import io.github.javaquasar.hazelcast.toolkit.spring.test.MemberMapBindingTestSupport;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.Mockito.mockStatic;

class Boot4MemberMapBindingTest extends MemberMapBindingTestSupport {

    @Override
    protected void withoutHazelcastStartup(Runnable assertions) {
        try (var members = mockStatic(Hazelcast.class);
             var clients = mockStatic(HazelcastClient.class)) {
            assertAll(assertions::run, members::verifyNoInteractions, clients::verifyNoInteractions);
        }
    }
}
