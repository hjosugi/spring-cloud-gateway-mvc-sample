package io.github.hjosugi.gateway.logging;

import java.util.Locale;

/** The four points at which a request and its response are logged, in the order they are passed. */
public enum Hop {

    CLIENT_TO_GATEWAY, GATEWAY_TO_UPSTREAM, UPSTREAM_TO_GATEWAY, GATEWAY_TO_CLIENT;

    /** For example {@code gateway_to_sample_api}: stable, lower case, safe as a field value to filter on. */
    public String id(String upstreamName) {
        return text(upstreamName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_"), "_to_");
    }

    /** For example {@code gateway->sample-api}. */
    public String label(String upstreamName) {
        return text(upstreamName, "->");
    }

    private String text(String upstream, String arrow) {
        return switch (this) {
            case CLIENT_TO_GATEWAY -> "client" + arrow + "gateway";
            case GATEWAY_TO_UPSTREAM -> "gateway" + arrow + upstream;
            case UPSTREAM_TO_GATEWAY -> upstream + arrow + "gateway";
            case GATEWAY_TO_CLIENT -> "gateway" + arrow + "client";
        };
    }
}
