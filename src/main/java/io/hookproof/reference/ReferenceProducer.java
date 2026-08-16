package io.hookproof.reference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.hookproof.verify.Hmac;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A small but complete webhook delivery engine, used as the suite's own test subject.
 *
 * <p>It is built the same way the Apicurio Registry slice is: retry state lives on the queued
 * delivery rather than on a thread, a scheduled dispatcher polls for work that has come due, and
 * claiming a delivery is a compare and swap so two dispatchers cannot send the same event twice.
 * The queue is in memory rather than in a database, which is the one structural difference, and it
 * does not matter for anything the conformance suite asks.
 *
 * <p>Its purpose is to make the suite falsifiable. A suite that has only ever run against one
 * target cannot tell you whether a failure is a real defect or a bug in the check, so this engine
 * can be configured to behave correctly or incorrectly on each axis and the suite has to agree.
 */
public final class ReferenceProducer implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /**
     * Poll interval of the dispatcher. Kept small deliberately: a scheduler tick quantises every
     * observed backoff, so a slow tick would show up in the suite's own measurements as jitter that
     * the engine never applied.
     */
    private static final long TICK_MILLIS = 25;

    private enum Status {
        PENDING, IN_FLIGHT, DELIVERED, FAILED
    }

    private record Subscription(String id, String targetUrl, String secret) {
    }

    private static final class QueuedDelivery {
        final String deliveryId = UUID.randomUUID().toString();
        final String subscriptionId;
        final String eventId;
        final String body;
        final long generation;
        final AtomicReference<Status> status = new AtomicReference<>(Status.PENDING);
        volatile int attemptCount;
        volatile long nextRetryAt;

        QueuedDelivery(String subscriptionId, String eventId, String body, long generation) {
            this.subscriptionId = subscriptionId;
            this.eventId = eventId;
            this.body = body;
            this.generation = generation;
            this.nextRetryAt = System.currentTimeMillis();
        }
    }

    private final Policy policy;
    private final HttpClient http;
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
    private final Map<String, QueuedDelivery> queue = new ConcurrentHashMap<>();
    private final ScheduledExecutorService dispatcher;
    private final ExecutorService senders;
    private final AtomicLong generation = new AtomicLong();
    private final AtomicInteger inFlight = new AtomicInteger();

    public ReferenceProducer(Policy policy) {
        this.policy = policy;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.senders = Executors.newCachedThreadPool(runnable -> {
            Thread t = new Thread(runnable, "reference-sender");
            t.setDaemon(true);
            return t;
        });
        this.dispatcher = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread t = new Thread(runnable, "reference-dispatcher");
            t.setDaemon(true);
            return t;
        });
        this.dispatcher.scheduleAtFixedRate(this::tick, TICK_MILLIS, TICK_MILLIS, TimeUnit.MILLISECONDS);
    }

    public Policy policy() {
        return policy;
    }

    public String subscribe(String targetUrl, String secret) {
        String id = UUID.randomUUID().toString();
        subscriptions.put(id, new Subscription(id, targetUrl, secret));
        return id;
    }

    /** Queues exactly one CloudEvent for the subscription and returns its event id. */
    public String emit(String subscriptionId) {
        Subscription subscription = subscriptions.get(subscriptionId);
        if (subscription == null) {
            throw new IllegalArgumentException("no such subscription " + subscriptionId);
        }
        String eventId = UUID.randomUUID().toString();
        QueuedDelivery delivery = new QueuedDelivery(
                subscriptionId, eventId, cloudEvent(eventId), generation.get());
        queue.put(delivery.deliveryId, delivery);
        return eventId;
    }

    /**
     * Forgets every subscription and abandons the queue.
     *
     * <p>The generation counter is what makes this safe between probes. An attempt already picked
     * up by a sender checks its generation before writing to the socket, so a delivery from the
     * previous scenario cannot land in the middle of the next one and be counted there.
     */
    public void reset() {
        generation.incrementAndGet();
        subscriptions.clear();
        queue.clear();
        long deadline = System.nanoTime() + Duration.ofMillis(750).toNanos();
        while (inFlight.get() > 0 && System.nanoTime() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        long currentGeneration = generation.get();
        for (QueuedDelivery delivery : queue.values()) {
            if (delivery.generation != currentGeneration) {
                continue;
            }
            if (delivery.status.get() != Status.PENDING || delivery.nextRetryAt > now) {
                continue;
            }
            // Compare and swap claim. Only the caller that flips PENDING to IN_FLIGHT sends.
            if (!delivery.status.compareAndSet(Status.PENDING, Status.IN_FLIGHT)) {
                continue;
            }
            inFlight.incrementAndGet();
            senders.submit(() -> {
                try {
                    attempt(delivery);
                } finally {
                    inFlight.decrementAndGet();
                }
            });
        }
    }

    private void attempt(QueuedDelivery delivery) {
        Subscription subscription = subscriptions.get(delivery.subscriptionId);
        if (subscription == null || delivery.generation != generation.get()) {
            return; // abandoned by a reset
        }

        delivery.attemptCount++;
        String body = policy.regenerateEventIdPerAttempt()
                ? cloudEvent(UUID.randomUUID().toString())
                : delivery.body;

        HttpRequest request = buildRequest(subscription, delivery, body);

        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                delivery.status.set(Status.DELIVERED);
                return;
            }
            if (!isRetriable(status)) {
                delivery.status.set(Status.FAILED);
                return;
            }
            reschedule(delivery, retryAfterMillis(response).orElse(-1L));
        } catch (IOException | InterruptedException e) {
            // Timeouts and resets both land here. A transport failure says nothing about whether
            // the request was valid, so it is always worth another attempt.
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            reschedule(delivery, -1L);
        }
    }

    private HttpRequest buildRequest(Subscription subscription, QueuedDelivery delivery, String body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(subscription.targetUrl()))
                .timeout(policy.requestTimeout())
                .header("Content-Type", "application/cloudevents+json; charset=utf-8")
                .header("User-Agent", "hookproof-reference/0.1")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));

        switch (policy.signing()) {
            case NONE -> {
                // deliberately unsigned
            }
            case BODY_ONLY_HMAC -> {
                byte[] mac = Hmac.sha256(
                        subscription.secret().getBytes(StandardCharsets.UTF_8),
                        body.getBytes(StandardCharsets.UTF_8));
                builder.header("X-Registry-Signature", Hmac.hex(mac));
                builder.header("X-Registry-Delivery-Id", delivery.deliveryId);
            }
            case STANDARD_WEBHOOKS -> {
                long timestamp = Instant.now().getEpochSecond();
                String toSign = delivery.deliveryId + "." + timestamp + "." + body;
                byte[] mac = Hmac.sha256(
                        Hmac.decodeSecret(subscription.secret()),
                        toSign.getBytes(StandardCharsets.UTF_8));
                builder.header("webhook-id", delivery.deliveryId);
                builder.header("webhook-timestamp", String.valueOf(timestamp));
                builder.header("webhook-signature", "v1," + Hmac.base64(mac));
            }
        }
        return builder.build();
    }

    /**
     * The retry classification.
     *
     * <p>Splitting on "5xx retry, 4xx permanent" is the reasoning most engines use, and it is right
     * about every status except one. 429 means the request was fine and the receiver wants it again
     * later, so treating it as permanent drops the event exactly when the receiver asked for room.
     */
    private boolean isRetriable(int status) {
        if (status == 429) {
            return policy.retryOn429();
        }
        if (status >= 400 && status < 500) {
            return false;
        }
        return true;
    }

    private void reschedule(QueuedDelivery delivery, long retryAfterMillis) {
        if (delivery.attemptCount >= policy.maxAttempts()) {
            delivery.status.set(Status.FAILED);
            return;
        }
        long delay = policy.backoffFor(delivery.attemptCount);
        if (policy.jitter()) {
            delay = (long) (delay * (0.5 + ThreadLocalRandom.current().nextDouble() * 0.5));
        }
        if (policy.honourRetryAfter() && retryAfterMillis >= 0) {
            delay = retryAfterMillis;
        }
        delivery.nextRetryAt = System.currentTimeMillis() + delay;
        delivery.status.set(Status.PENDING);
    }

    private static java.util.Optional<Long> retryAfterMillis(HttpResponse<String> response) {
        return response.headers().firstValue("Retry-After").flatMap(raw -> {
            String value = raw.trim();
            try {
                return java.util.Optional.of(Long.parseLong(value) * 1000L);
            } catch (NumberFormatException ignored) {
                // Retry-After may also be an HTTP-date.
            }
            try {
                ZonedDateTime when = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
                long millis = Duration.between(Instant.now(), when.toInstant()).toMillis();
                return java.util.Optional.of(Math.max(0, millis));
            } catch (Exception ignored) {
                return java.util.Optional.empty();
            }
        });
    }

    private String cloudEvent(String eventId) {
        ObjectNode event = MAPPER.createObjectNode();
        event.put("specversion", "1.0");
        event.put("id", eventId);
        event.put("source", "/hookproof/reference");
        event.put("type", "io.hookproof.reference.artifact.created");
        event.put("time", Instant.now().toString());
        event.put("datacontenttype", "application/json");
        ObjectNode data = event.putObject("data");
        data.put("groupId", "default");
        data.put("artifactId", "conformance-probe");
        data.put("version", "1");
        try {
            return MAPPER.writeValueAsString(event);
        } catch (Exception e) {
            throw new IllegalStateException("could not serialise the event", e);
        }
    }

    @Override
    public void close() {
        dispatcher.shutdownNow();
        senders.shutdownNow();
    }
}
