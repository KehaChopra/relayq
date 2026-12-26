package io.github.kehachopra.relayq;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.kehachopra.relayq.config.RetryProperties;
import io.github.kehachopra.relayq.worker.Backoff;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class BackoffTest {
    private final Backoff backoff =
            new Backoff(new RetryProperties(Duration.ofSeconds(1), Duration.ofMinutes(5)));

    @Test
    void limitDoublesThenStopsAtTheMaximum() {
        assertThat(backoff.limit(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(backoff.limit(4)).isEqualTo(Duration.ofSeconds(8));
        assertThat(backoff.limit(10)).isEqualTo(Duration.ofMinutes(5));
        assertThat(backoff.limit(1000)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void delayIsRandomWithinTheLimit() {
        for (int i = 0; i < 1000; i++) {
            assertThat(backoff.delay(3)).isBetween(Duration.ZERO, Duration.ofSeconds(4));
        }
    }
}
