package io.github.javaquasar.hazelcast.toolkit.springboot3.config;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.core.Hazelcast;
import io.github.javaquasar.hazelcast.toolkit.spring.test.MemberMapBindingTestSupport;
import io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient.MultiClientBindings;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.Mockito.mockStatic;

class Boot3MemberMapBindingTest extends MemberMapBindingTestSupport {

    @Override
    protected void withoutHazelcastStartup(Runnable assertions) {
        try (var members = mockStatic(Hazelcast.class);
             var clients = mockStatic(HazelcastClient.class)) {
            assertAll(assertions::run, members::verifyNoInteractions, clients::verifyNoInteractions);
        }
    }

    @Test
    void multiClientModeStillRejectsTheMemberSubtree() throws IOException {
        var bindings = new MultiClientBindings("orders", List.of(
                new MultiClientBindings.Binding("orders", "ordersClient", null, List.of()),
                new MultiClientBindings.Binding("catalog", "catalogClient", null, List.of())));
        assertRejected(application(memberYaml(VALID_MAP))
                .withPropertyValues("hazelcast.toolkit.multi-client.enabled=true")
                .withBean(MultiClientBindings.class, () -> bindings),
                "Remove single-instance setting hazelcast.toolkit.member", "hazelcast.toolkit.multi-client.enabled");
    }
}
