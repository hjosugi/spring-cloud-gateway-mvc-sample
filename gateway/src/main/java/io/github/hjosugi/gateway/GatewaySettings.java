package io.github.hjosugi.gateway;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.MediaType;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * The {@code gateway} section of {@code application.yaml}. The values and their defaults are all in that file;
 * this type only gives them names and checks that none is missing.
 */
@Validated
@ConfigurationProperties("gateway")
public record GatewaySettings(@NotNull @Valid Upstream upstream, @NotNull @Valid Additional additional,
        @NotNull @Valid ExchangeLog exchangeLog, @NotNull @Valid WiretapSettings wiretap,
        @NotEmpty List<String> hopByHopHeaders) {

    public record Upstream(@NotBlank String name, @NotNull URI uri, @NotNull Duration connectTimeout,
            @NotNull Duration responseTimeout, @Positive int maxConnections,
            @NotNull Duration validateAfterInactivity, @NotNull Duration idleTimeout, @NotNull Duration timeToLive) {
    }

    public record Additional(boolean enabled, @NotBlank String field, @NotEmpty List<MediaType> mediaTypes,
            @NotNull DataSize maxBodySize) {
    }

    public record ExchangeLog(boolean enabled, @NotBlank String logger, @NotEmpty List<String> maskKeys,
            @NotNull List<String> maskHeaders, @NotNull String maskValue, @NotNull DataSize maxBodySize) {
    }

    public record WiretapSettings(boolean enabled, @NotBlank String logger) {
    }
}
