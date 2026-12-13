package io.github.hjosugi.sampleapi;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** The {@code sample-api} section of {@code application.yaml}. */
@ConfigurationProperties("sample-api")
public record SampleApiSettings(Capture capture, List<Account> accounts) {

    public record Capture(boolean enabled, String token, int maxIds, int maxRequestsPerId) {
    }

    public record Account(String username, String displayName, String email, String password) {
    }
}
