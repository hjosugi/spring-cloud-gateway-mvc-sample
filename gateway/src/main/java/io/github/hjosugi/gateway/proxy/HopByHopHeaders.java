package io.github.hjosugi.gateway.proxy;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Header fields that describe one connection, not the message. An intermediary handles them itself on each side;
 * every other field is end-to-end and is forwarded untouched. The fixed names come from
 * {@code gateway.hop-by-hop-headers}; a sender adds more by listing them in its {@code Connection} header.
 */
final class HopByHopHeaders {

    private final Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    HopByHopHeaders(List<String> configured, Iterable<String> connectionValues) {
        names.addAll(configured);
        for (String value : connectionValues) {
            for (String option : value.split(",")) {
                if (!option.isBlank()) {
                    names.add(option.trim());
                }
            }
        }
    }

    boolean contains(String name) {
        return names.contains(name);
    }
}
