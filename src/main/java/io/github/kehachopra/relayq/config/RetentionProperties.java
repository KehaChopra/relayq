package io.github.kehachopra.relayq.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param keep      how long succeeded jobs are kept; also how long their idempotency keys block repeats
 * @param batchSize most jobs deleted by one statement
 */
@ConfigurationProperties("relayq.retention")
public record RetentionProperties(Duration keep, int batchSize) {
    public RetentionProperties {
        if (keep.isNegative() || batchSize < 1) {
            throw new IllegalArgumentException("relayq.retention needs keep >= 0 and batch-size >= 1");
        }
    }
}
