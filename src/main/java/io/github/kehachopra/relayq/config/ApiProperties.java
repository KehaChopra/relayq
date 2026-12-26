package io.github.kehachopra.relayq.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("relayq.api")
public record ApiProperties(boolean enabled, String key) {
}
