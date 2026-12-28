package io.github.javaquasar.experiment.lock;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.cp.CPSubsystem;
import com.hazelcast.cp.lock.FencedLock;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class SpringLockTest {
    private static final String JOB = "job";
    private static final String JOB_INSTANCE = "jobInstance";

    @Test
    void usesOnlyTheExplicitlyQualifiedBorrowedInstanceAndDoesNotOwnItsLifecycle() {
        HazelcastInstance selected = mock(HazelcastInstance.class);
        HazelcastInstance other = mock(HazelcastInstance.class);
        CPSubsystem cp = mock(CPSubsystem.class);
        FencedLock lock = mock(FencedLock.class);
        when(selected.getCPSubsystem()).thenReturn(cp);
        when(cp.getLock(JOB)).thenReturn(lock);
        when(lock.tryLockAndGetFence()).thenReturn(41L);

        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JOB_INSTANCE, HazelcastInstance.class, () -> selected,
                    definition -> definition.setDestroyMethodName(""));
            context.registerBean("otherInstance", HazelcastInstance.class, () -> other, definition -> {
                definition.setPrimary(true);
                definition.setDestroyMethodName("");
            });
            context.register(LockConfiguration.class);
            context.refresh();

            HazelcastFencedLockTemplate template = context.getBean(HazelcastFencedLockTemplate.class);
            verifyNoInteractions(selected, other, cp, lock);
            assertEquals("fence:41", template.execute(JOB, Duration.ZERO, fence -> "fence:" + fence));
        }

        InOrder order = inOrder(selected, cp, lock);
        order.verify(selected).getCPSubsystem();
        order.verify(cp).getLock(JOB);
        order.verify(lock).tryLockAndGetFence();
        order.verify(lock).unlock();
        verifyNoMoreInteractions(selected, cp, lock);
        verifyNoInteractions(other);
    }

    @Configuration(proxyBeanMethods = false)
    static class LockConfiguration {
        @Bean
        HazelcastFencedLockTemplate lockTemplate(@Qualifier(JOB_INSTANCE) HazelcastInstance instance) {
            return new HazelcastFencedLockTemplate(instance, Set.of(JOB));
        }
    }
}
