package io.github.javaquasar.hazelcast.toolkit.springboot3.multiclient;

import java.util.HashSet;
import java.util.List;

/**
 * Two explicit, application-owned client bindings. The default is used only
 * for annotated listeners without a named assignment, never for failover.
 * @since 0.35.0
 */
public record MultiClientBindings(String defaultId, List<Binding> bindings) {

    public MultiClientBindings {
        bindings = List.copyOf(bindings);
        if (bindings.size() != 2) {
            throw new IllegalArgumentException("Expected exactly two client bindings");
        }
        var ids = new HashSet<String>();
        var names = new HashSet<String>();
        for (var binding : bindings) {
            if (!ids.add(binding.id())) {
                throw new IllegalArgumentException("Duplicate client ID");
            }
            unique(names, binding.clientBean());
            if (binding.managerBean() != null) unique(names, binding.managerBean());
            binding.listenerBeans().forEach(name -> unique(names, name));
        }
        if (!ids.contains(defaultId)) {
            throw new IllegalArgumentException("Default must be a bound client ID");
        }
        if ((bindings.get(0).managerBean() == null) != (bindings.get(1).managerBean() == null)) {
            throw new IllegalArgumentException("Bind JCache managers for both clients or neither");
        }
    }

    private static void unique(HashSet<String> names, String name) {
        if (name == null || name.isBlank() || !names.add(name)) {
            throw new IllegalArgumentException("Expected distinct nonblank singleton bean names");
        }
    }

    /** Use canonical bean names. A null managerBean selects the IMap-only path. */
    public record Binding(String id, String clientBean, String managerBean, List<String> listenerBeans) {
        public Binding {
            if (id == null || !id.matches("[a-z][a-z0-9-]{0,31}")) {
                throw new IllegalArgumentException("Client ID must match [a-z][a-z0-9-]{0,31}");
            }
            listenerBeans = List.copyOf(listenerBeans);
        }
    }
}
