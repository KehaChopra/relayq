package io.github.kehachopra.relayq.receiver;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;

/**
 * A stand-in for a customer's server, for demos, tests and experiments only. It can be slow or
 * unreliable on purpose, and it counts deliveries per job so duplicates are visible.
 */
public class TestReceiver implements AutoCloseable {
    public record Delivery(String body, String timestamp, String signature) {
    }

    private final HttpServer server;
    private final long latencyMillis;
    private final IntUnaryOperator statusForAttempt;
    private final Map<String, AtomicInteger> accepted = new ConcurrentHashMap<>();
    private volatile Delivery last;

    /** @param statusForAttempt the HTTP status to answer with, given the attempt number */
    public TestReceiver(int port, long latencyMillis, IntUnaryOperator statusForAttempt) throws IOException {
        this.latencyMillis = latencyMillis;
        this.statusForAttempt = statusForAttempt;
        server = HttpServer.create(new InetSocketAddress(port), 1024);
        server.createContext("/hook", this::receive);
        server.createContext("/stats", exchange -> respond(exchange, 200,
                "{\"unique\":%d,\"total\":%d}".formatted(unique(), total())));
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    private void receive(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        var headers = exchange.getRequestHeaders();
        last = new Delivery(body, headers.getFirst("X-RelayQ-Timestamp"), headers.getFirst("X-RelayQ-Signature"));
        try {
            Thread.sleep(latencyMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        int status = statusForAttempt.applyAsInt(Integer.parseInt(headers.getFirst("X-RelayQ-Attempt")));
        if (status == 200) {
            accepted.computeIfAbsent(headers.getFirst("X-RelayQ-Job-Id"), id -> new AtomicInteger())
                    .incrementAndGet();
        }
        respond(exchange, status, "{}");
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort() + "/hook";
    }

    public int unique() {
        return accepted.size();
    }

    public int total() {
        return accepted.values().stream().mapToInt(AtomicInteger::get).sum();
    }

    public Delivery last() {
        return last;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /** Arguments: port, latency in ms, percentage of requests to fail. */
    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 9000;
        long latency = args.length > 1 ? Long.parseLong(args[1]) : 50;
        int failPercent = args.length > 2 ? Integer.parseInt(args[2]) : 0;
        TestReceiver receiver = new TestReceiver(port, latency,
                attempt -> ThreadLocalRandom.current().nextInt(100) < failPercent ? 503 : 200);
        System.out.printf("Test receiver at %s (%d ms latency, %d%% failures)%n",
                receiver.url(), latency, failPercent);
    }
}
