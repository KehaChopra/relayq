package io.github.kehachopra.relayq.config;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("relayq.webhook")
public record WebhookProperties(Set<String> allowedHosts, String secret, Duration timeout) {

    /** True only for http(s) URLs whose host is on the allowlist. */
    public boolean allows(URI uri) {
        return uri.getHost() != null
                && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                && uri.getUserInfo() == null
                && allowedHosts.contains(uri.getHost().toLowerCase(Locale.ROOT));
    }
}
