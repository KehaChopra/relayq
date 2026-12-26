package io.github.kehachopra.relayq.worker;

import io.github.kehachopra.relayq.config.RetryProperties;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Component;

/**
 * Exponential backoff with full jitter: a random wait between zero and a limit that doubles with each
 * attempt. The randomness stops jobs that failed together from all retrying together.
 */
@Component
public class Backoff {
    private final RetryProperties config;

    public Backoff(RetryProperties config) {
        this.config = config;
    }

    public Duration limit(int attempt) {
        long doubled = config.baseDelay().toMillis() << Math.min(attempt - 1, 20);
        return Duration.ofMillis(Math.min(doubled, config.maxDelay().toMillis()));
    }

    public Duration delay(int attempt) {
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(limit(attempt).toMillis() + 1));
    }
}
