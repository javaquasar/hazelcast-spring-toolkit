package io.github.javaquasar.hazelcast.toolkit.hazelcast.internal;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** Validates toolkit connection inputs without resolving hosts or reporting their values. */
public final class HazelcastConnectionValidator {

    public static final String SHARED_SEEDS = "hazelcast.toolkit.network.seed-members";
    public static final String CLIENT_SEEDS = "hazelcast.client.network.cluster-members";
    public static final String MEMBER_SEEDS = "hazelcast.toolkit.member.network.join.tcp-ip-members";

    // TcpIpConfig accepts multiple addresses in a single list entry.
    private static final Pattern MEMBER_SEPARATOR = Pattern.compile("[,; ]+");

    private HazelcastConnectionValidator() {
    }

    // Keep the winning alias through the existing List-based factory API.
    private static final class ResolvedSeeds extends AbstractList<String> {
        private final List<String> values;
        private final String path;

        private ResolvedSeeds(List<String> seeds, String path) {
            this.values = List.copyOf(seeds);
            this.path = path;
        }

        @Override
        public String get(int index) {
            return values.get(index);
        }

        @Override
        public int size() {
            return values.size();
        }
    }

    public static List<String> resolvedSeeds(List<String> seeds, String path) {
        validateEntries(seeds, path);
        return new ResolvedSeeds(seeds, path);
    }

    public static void validateEntries(List<String> seeds, String path) {
        for (int i = 0; i < seeds.size(); i++) {
            String seed = seeds.get(i);
            if (seed == null || seed.isBlank()) {
                throw invalidAddress(path + "[" + i + "]");
            }
        }
    }

    public static void validateEffectiveSeeds(List<String> original, List<String> effective, String fallbackPath) {
        for (int i = 0; i < effective.size(); i++) {
            String address = effective.get(i);
            if (address == null || !validAddress(address.strip())) {
                throw invalidAddress(seedPath(original, address, fallbackPath, i));
            }
        }
    }

    private static String seedPath(List<String> original, String address, String fallbackPath, int index) {
        // TcpIpConfig splits grouped members, and customizers can reorder or replace entries.
        if (original != null && address != null) {
            for (int i = 0; i < original.size(); i++) {
                String entry = original.get(i);
                if (entry.equals(address) || (MEMBER_SEEDS.equals(fallbackPath)
                        && Arrays.asList(MEMBER_SEPARATOR.split(entry.trim())).contains(address))) {
                    String path = original instanceof ResolvedSeeds seeds ? seeds.path : fallbackPath;
                    return path + "[" + i + "]";
                }
            }
        }
        return fallbackPath + "[" + index + "]";
    }

    public static void validateAddress(String address, String path) {
        if (!validAddress(address)) {
            throw invalidAddress(path);
        }
    }

    private static boolean validAddress(String address) {
        int colon = address.lastIndexOf(':');
        if (address.isBlank() || colon == 0) {
            return false;
        }
        // A bare IPv6 literal has no unambiguous port, even if its last segment is numeric.
        if (colon < 0 || (colon != address.indexOf(':') && address.charAt(colon - 1) != ']')) {
            return true;
        }
        try {
            int port = Integer.parseInt(address.substring(colon + 1));
            return port >= 1 && port <= 65535;
        } catch (NumberFormatException ignored) {
            // The parse exception contains the supplied value. Do not retain it as a cause.
            return false;
        }
    }

    private static IllegalArgumentException invalidAddress(String path) {
        return new IllegalArgumentException(path + " must be a non-blank address "
                + "with an optional port in the range 1-65535");
    }
}
