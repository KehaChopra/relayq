package io.github.kehachopra.relayq.api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

public record SubmitJobRequest(@NotBlank @Size(max = 2000) String targetUrl,
                               @NotNull JsonNode payload,
                               @Min(1) @Max(20) Integer maxAttempts,
                               @Min(0) @Max(86400) Integer delaySeconds) {
    static final int DEFAULT_MAX_ATTEMPTS = 5;

    int maxAttemptsOrDefault() {
        return maxAttempts == null ? DEFAULT_MAX_ATTEMPTS : maxAttempts;
    }

    int delayOrDefault() {
        return delaySeconds == null ? 0 : delaySeconds;
    }
}
