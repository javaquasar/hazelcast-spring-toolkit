package io.github.javaquasar.hazelcast.toolkit.spring.compact;

import com.hazelcast.nio.serialization.compact.CompactSerializer;
import io.github.javaquasar.hazelcast.toolkit.hazelcast.compact.CompactClientConfigSupport;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.HierarchicalBeanFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.ResolvableType;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;

/** Match the declared target class but keep Spring's proxy for serialization. */
public final class SpringCompactSerializerResolver implements CompactClientConfigSupport.SerializerResolver {
    private final ListableBeanFactory beans;

    public SpringCompactSerializerResolver(ListableBeanFactory beans) {
        this.beans = beans;
    }

    @Override
    public CompactSerializer<?> resolve(Class<? extends CompactSerializer<?>> serializerClass) {
        var matches = new LinkedHashMap<String, CompactSerializer<?>>();
        var requested = ResolvableType.forClass(serializerClass).as(CompactSerializer.class);
        String[] names = BeanFactoryUtils.beanNamesForTypeIncludingAncestors(beans, CompactSerializer.class, true, false);
        for (String name : names) {
            Class<?> type = beans.getType(name, false);
            if (type != null && !type.isInterface() && !Proxy.isProxyClass(type)
                    && !serializerClass.isAssignableFrom(type) && !type.isAssignableFrom(serializerClass)) {
                continue;
            }
            if (!requested.hasUnresolvableGenerics() && hasIncompatibleValueType(name, requested)) {
                continue;
            }
            CompactSerializer<?> bean = beans.getBean(name, CompactSerializer.class);
            if (serializerClass.isAssignableFrom(AopProxyUtils.ultimateTargetClass(bean))) {
                matches.put(name, bean);
            }
        }
        if (matches.size() > 1) {
            throw new IllegalStateException("Ambiguous CompactSerializer " + serializerClass.getName()
                    + ": " + String.join(", ", matches.keySet()));
        }
        return matches.isEmpty() ? null : matches.values().iterator().next();
    }

    private boolean hasIncompatibleValueType(String name, ResolvableType requested) {
        BeanFactory owner = beans;
        // A local singleton without a definition still hides the parent's metadata.
        while (owner instanceof HierarchicalBeanFactory hierarchy && !hierarchy.containsLocalBean(name)) {
            owner = hierarchy.getParentBeanFactory();
        }
        if (!(owner instanceof ConfigurableListableBeanFactory factory) || !factory.containsBeanDefinition(name)) {
            return false;
        }
        var declared = factory.getMergedBeanDefinition(name).getResolvableType().as(CompactSerializer.class);
        // Compare the generic declarations: resolving just the class would erase wildcard bounds.
        return declared != ResolvableType.NONE && !declared.hasUnresolvableGenerics()
                && !declared.isAssignableFrom(requested);
    }
}
