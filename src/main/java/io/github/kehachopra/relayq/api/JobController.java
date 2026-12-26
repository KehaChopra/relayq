package io.github.kehachopra.relayq.api;

import io.github.kehachopra.relayq.config.WebhookProperties;
import io.github.kehachopra.relayq.job.Job;
import io.github.kehachopra.relayq.job.JobRepository;
import io.github.kehachopra.relayq.job.JobStatus;
import jakarta.validation.Valid;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/jobs")
@ConditionalOnBooleanProperty("relayq.api.enabled")
public class JobController {
    private static final int MAX_PAYLOAD_BYTES = 64 * 1024;
    private static final int MAX_PAGE = 100;

    private final JobRepository jobs;
    private final WebhookProperties webhook;

    public JobController(JobRepository jobs, WebhookProperties webhook) {
        this.jobs = jobs;
        this.webhook = webhook;
    }

    /** 201 for a new job, 200 for a repeat of the same request, 409 if the key was used for something else. */
    @PostMapping
    public ResponseEntity<JobResponse> submit(@RequestHeader("Idempotency-Key") String key,
                                              @Valid @RequestBody SubmitJobRequest request) {
        if (key.isBlank() || key.length() > 200) {
            throw badRequest("Idempotency-Key must be 1 to 200 characters");
        }
        requireAllowedTarget(request.targetUrl());
        String payload = request.payload().toString();
        if (payload.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "payload is larger than 64 KB");
        }

        String hash = sha256(String.join("\n", request.targetUrl(), payload,
                String.valueOf(request.maxAttemptsOrDefault()), String.valueOf(request.delayOrDefault())));
        Optional<Job> created = jobs.insertIfAbsent(key, hash, request.targetUrl(), payload,
                request.maxAttemptsOrDefault(), request.delayOrDefault());
        if (created.isPresent()) {
            return ResponseEntity.created(URI.create("/jobs/" + created.get().id()))
                    .body(JobResponse.from(created.get()));
        }
        Job existing = jobs.findByKey(key).orElseThrow();
        if (!existing.requestHash().equals(hash)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Idempotency-Key was already used with a different request");
        }
        return ResponseEntity.ok(JobResponse.from(existing));
    }

    @GetMapping("/{id}")
    public JobResponse get(@PathVariable UUID id) {
        return jobs.findById(id).map(JobResponse::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "job not found"));
    }

    @GetMapping
    public List<JobResponse> list(@RequestParam JobStatus status, @RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw badRequest("limit must be 1 to " + MAX_PAGE);
        }
        return jobs.findByStatus(status, limit).stream().map(JobResponse::from).toList();
    }

    @PostMapping("/{id}/retry")
    public JobResponse retry(@PathVariable UUID id) {
        return jobs.requeueDead(id).map(JobResponse::from).orElseThrow(() -> jobs.findById(id).isPresent()
                ? new ResponseStatusException(HttpStatus.CONFLICT, "only DEAD jobs can be retried")
                : new ResponseStatusException(HttpStatus.NOT_FOUND, "job not found"));
    }

    private void requireAllowedTarget(String targetUrl) {
        try {
            if (webhook.allows(URI.create(targetUrl))) {
                return;
            }
        } catch (IllegalArgumentException e) {
            throw badRequest("targetUrl is not a valid URL");
        }
        throw badRequest("targetUrl host is not on the allowlist");
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
