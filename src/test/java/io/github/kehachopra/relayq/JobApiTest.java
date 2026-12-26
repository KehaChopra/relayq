package io.github.kehachopra.relayq;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class JobApiTest extends IntegrationTest {
    private static final String BODY = """
            {"targetUrl":"http://localhost:9/hook","payload":{"order":42}}""";

    @Test
    void submitsAndReadsAJob() throws Exception {
        HttpResponse<String> created = submit("order-42", BODY);
        assertThat(created.statusCode()).isEqualTo(201);
        String location = created.headers().firstValue("Location").orElseThrow();

        HttpResponse<String> found = send(request(location).GET());
        assertThat(found.statusCode()).isEqualTo(200);
        assertThat(found.body()).contains("\"idempotencyKey\":\"order-42\"").doesNotContain("requestHash");
    }

    @Test
    void repeatingARequestReturnsTheSameJob() throws Exception {
        HttpResponse<String> first = submit("same", BODY);
        HttpResponse<String> second = submit("same", BODY);
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(second.body()).isEqualTo(first.body());
    }

    @Test
    void reusingAKeyForADifferentRequestIsAConflict() throws Exception {
        submit("same", BODY);
        assertThat(submit("same", BODY.replace("42", "43")).statusCode()).isEqualTo(409);
    }

    @Test
    void oneHundredSimultaneousDuplicatesCreateOneJob() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return submit("race", BODY).statusCode();
                }));
            }
            start.countDown();
        }
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> result : results) {
            codes.add(result.get());
        }
        assertThat(codes).containsOnly(200, 201);
        assertThat(codes.stream().filter(c -> c == 201)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM jobs", Integer.class)).isEqualTo(1);
    }

    @Test
    void rejectsBadInput() throws Exception {
        assertThat(submit("a", BODY.replace("localhost", "169.254.169.254")).statusCode()).isEqualTo(400);
        assertThat(submit("b", BODY.replace("http:", "file:")).statusCode()).isEqualTo(400);
        assertThat(submit("c", "{\"payload\":{}}").statusCode()).isEqualTo(400);
        assertThat(submit("d", BODY.replace("42", "\"" + "x".repeat(70_000) + "\"")).statusCode()).isEqualTo(413);
        assertThat(send(request("/jobs").POST(HttpRequest.BodyPublishers.ofString(BODY))).statusCode())
                .as("missing idempotency key").isEqualTo(400);
        assertThat(send(request("/jobs?status=DEAD&limit=1000").GET()).statusCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM jobs", Integer.class)).isZero();
    }

    @Test
    void unknownJobIsNotFound() throws Exception {
        assertThat(send(request("/jobs/" + UUID.randomUUID()).GET()).statusCode()).isEqualTo(404);
    }

    @Test
    void requiresTheApiKey() throws Exception {
        URI uri = URI.create("http://localhost:" + env.getProperty("local.server.port") + "/jobs?status=DEAD");
        assertThat(send(HttpRequest.newBuilder(uri)).statusCode()).isEqualTo(401);
        assertThat(send(HttpRequest.newBuilder(uri).header("X-Api-Key", "wrong")).statusCode()).isEqualTo(401);
    }
}
