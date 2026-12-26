package io.github.kehachopra.relayq.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** @param baseDelay longest wait before the first retry; doubles each time, up to maxDelay */
@ConfigurationProperties("relayq.retry")
public record RetryProperties(Duration baseDelay, Duration maxDelay) {
}
