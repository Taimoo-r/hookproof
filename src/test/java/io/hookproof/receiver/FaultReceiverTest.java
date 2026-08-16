package io.hookproof.receiver;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The receiver is the instrument every measurement depends on, so it gets tested before anything
 * that uses it. A receiver that silently mangled a body would turn every signature check into a
 * false finding.
 */
class FaultReceiverTest {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static HttpResponse<String> post(String url, String body, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        for (int i = 0; i < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("records the exact request bytes and headers")
    void recordsRequestFaithfully() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.alwaysAccept())) {
            String body = "{\"unicode\":\"café ✓\",\"n\":1}";
            HttpResponse<String> response = post(receiver.url(), body, "X-Registry-Signature", "deadbeef");

            assertEquals(204, response.statusCode());
            assertEquals(1, receiver.deliveryCount());

            Delivery delivery = receiver.deliveries().get(0);
            assertEquals("POST", delivery.method());
            assertEquals("/hook", delivery.path());
            assertEquals(body, delivery.bodyAsString());
            assertEquals("deadbeef", delivery.header("x-registry-signature").orElseThrow());
        }
    }

    @Test
    @DisplayName("rejects the configured number of attempts, then accepts")
    void rejectsThenAccepts() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.rejectThenAccept(2, 500))) {
            assertEquals(500, post(receiver.url(), "{}").statusCode());
            assertEquals(500, post(receiver.url(), "{}").statusCode());
            assertEquals(204, post(receiver.url(), "{}").statusCode());
            assertEquals(3, receiver.deliveryCount());
        }
    }

    @Test
    @DisplayName("sends Retry-After alongside a 429")
    void sendsRetryAfter() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.rateLimitThenAccept(1, 7))) {
            HttpResponse<String> response = post(receiver.url(), "{}");

            assertEquals(429, response.statusCode());
            assertEquals("7", response.headers().firstValue("Retry-After").orElseThrow());
        }
    }

    @Test
    @DisplayName("a reset before the response reaches the client as a transport failure")
    void resetsConnection() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.resetThenAccept(1))) {
            assertThrows(IOException.class, () -> post(receiver.url(), "{}"));
            assertEquals(1, receiver.deliveryCount(), "the request still arrived before the abort");

            assertEquals(204, post(receiver.url(), "{}").statusCode());
        }
    }

    @Test
    @DisplayName("a truncated response body is a failure, not a success, for a client that reads it")
    void truncatedBodyFailsForBodyReadingClients() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.resetMidBodyThenAccept(1, 16))) {
            // The status line said 200, but the body never finished arriving. A client that waits
            // for the whole body sees this for what it is.
            assertThrows(IOException.class, () -> post(receiver.url(), "{}"));
            assertEquals(1, receiver.deliveryCount());
        }
    }

    @Test
    @DisplayName("closing without a response is distinguishable from a reset")
    void closesWithoutResponse() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.closeWithoutResponseThenAccept(1))) {
            assertThrows(IOException.class, () -> post(receiver.url(), "{}"));
            assertEquals(1, receiver.deliveryCount());
        }
    }

    @Test
    @DisplayName("a slow response still arrives intact, just late")
    void slowResponseArrivesLate() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.slowThenAccept(1_200))) {
            long started = System.nanoTime();
            HttpResponse<String> response = post(receiver.url(), "{}");
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

            assertEquals(200, response.statusCode());
            assertTrue(elapsedMillis >= 1_100, "the response should have been held back, took " + elapsedMillis + "ms");
        }
    }

    @Test
    @DisplayName("a dripped response is slow but complete, so a patient client sees a success")
    void drippedResponseIsStillComplete() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.dripResponse(8, 20))) {
            HttpResponse<String> response = post(receiver.url(), "{}");

            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("\"ok\""), "the body should arrive whole: " + response.body());
        }
    }

    @Test
    @DisplayName("Retry-After can be an HTTP-date, which is equally legal and easy to mishandle")
    void sendsRetryAfterAsHttpDate() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.rateLimitWithDateThenAccept(1, 30))) {
            HttpResponse<String> response = post(receiver.url(), "{}");

            assertEquals(429, response.statusCode());
            String retryAfter = response.headers().firstValue("Retry-After").orElseThrow();
            // Must parse as RFC 1123, which is what a producer reading this header has to handle.
            java.time.ZonedDateTime when = java.time.ZonedDateTime.parse(
                    retryAfter, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
            assertTrue(when.isAfter(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC)),
                    "the date should be in the future: " + retryAfter);
        }
    }

    @Test
    @DisplayName("handles a chunked request body, which some clients send by default")
    void parsesChunkedBody() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.alwaysAccept())) {
            String body = "{\"chunked\":true}";
            HttpRequest request = HttpRequest.newBuilder(URI.create(receiver.url()))
                    // Passing no content length makes the JDK client use chunked encoding.
                    .POST(HttpRequest.BodyPublishers.ofInputStream(
                            () -> new java.io.ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))))
                    .build();

            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());

            assertEquals(204, response.statusCode());
            assertEquals(body, receiver.deliveries().get(0).bodyAsString());
        }
    }

    @Test
    @DisplayName("keeps a connection alive across requests, as real producers expect")
    void supportsKeepAlive() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.alwaysAccept())) {
            post(receiver.url(), "{\"n\":1}");
            post(receiver.url(), "{\"n\":2}");

            assertEquals(2, receiver.deliveryCount());
            assertTrue(receiver.deliveries().get(1).reusedConnection(),
                    "the second request should arrive on the connection the first one opened");
        }
    }

    @Test
    @DisplayName("awaitQuiet returns once the traffic stops")
    void awaitQuietDetectsTheEndOfASequence() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.alwaysAccept())) {
            post(receiver.url(), "{}");

            long started = System.nanoTime();
            var deliveries = receiver.awaitQuiet(300, 5_000);
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

            assertEquals(1, deliveries.size());
            assertTrue(elapsedMillis < 4_000, "should return on quiet, not run to the cap");
        }
    }

    /**
     * Regression test for a real false finding. A fixed quiet period shorter than the producer's
     * next backoff step ends the observation early, and the check that consumes it reports "gave up
     * after N attempts" about an engine that had done nothing wrong. The settle rule has to widen
     * as the gaps widen.
     */
    @Test
    @DisplayName("a sequence with widening gaps is not cut short by a short quiet floor")
    void awaitSettledFollowsAGrowingSchedule() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.alwaysAccept())) {
            // Gaps of 200ms, 400ms and 800ms. A fixed 300ms quiet would stop after the second.
            Thread sender = new Thread(() -> {
                try {
                    post(receiver.url(), "{\"n\":1}");
                    Thread.sleep(200);
                    post(receiver.url(), "{\"n\":2}");
                    Thread.sleep(400);
                    post(receiver.url(), "{\"n\":3}");
                    Thread.sleep(800);
                    post(receiver.url(), "{\"n\":4}");
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            sender.start();

            var deliveries = receiver.awaitSettled(Integer.MAX_VALUE, 1_000, 300, 2.5, 20_000);
            sender.join();

            assertEquals(4, deliveries.size(),
                    "the widening schedule should have been followed to its end, not truncated");
        }
    }

    @Test
    @DisplayName("awaitSettled returns promptly once the expected count has arrived")
    void awaitSettledStopsEarlyOnTheExpectedCount() throws Exception {
        try (FaultReceiver receiver = FaultReceiver.start(Scenarios.alwaysAccept())) {
            post(receiver.url(), "{\"n\":1}");
            post(receiver.url(), "{\"n\":2}");

            long started = System.nanoTime();
            var deliveries = receiver.awaitSettled(2, 400, 10_000, 2.5, 30_000);
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

            assertEquals(2, deliveries.size());
            assertTrue(elapsedMillis < 3_000,
                    "meeting the expectation should end the wait without serving the 10s floor, took "
                            + elapsedMillis + "ms");
        }
    }
}
