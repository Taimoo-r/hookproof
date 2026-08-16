package io.hookproof.verify;

import io.hookproof.receiver.Delivery;
import io.hookproof.receiver.Headers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SignatureSchemeTest {

    private static final String SECRET = "a-test-secret";
    private static final String BODY = "{\"specversion\":\"1.0\",\"id\":\"abc\"}";

    private static Delivery deliveryWith(Headers headers) {
        return new Delivery(1, "POST", "/hook", headers, BODY.getBytes(StandardCharsets.UTF_8),
                System.currentTimeMillis(), System.nanoTime(), 12345, false);
    }

    @Test
    @DisplayName("Standard Webhooks verifies over id, timestamp and body")
    void standardWebhooksRoundTrip() {
        StandardWebhooksScheme scheme = new StandardWebhooksScheme();
        String deliveryId = "msg_123";
        long timestamp = Instant.now().getEpochSecond();
        String signature = "v1," + Hmac.base64(Hmac.sha256(
                Hmac.decodeSecret(SECRET),
                (deliveryId + "." + timestamp + "." + BODY).getBytes(StandardCharsets.UTF_8)));

        Headers headers = new Headers();
        headers.add("webhook-id", deliveryId);
        headers.add("webhook-timestamp", String.valueOf(timestamp));
        headers.add("webhook-signature", signature);
        Delivery delivery = deliveryWith(headers);

        assertTrue(scheme.detect(delivery));
        assertTrue(scheme.verify(delivery, SECRET).verified());
        assertFalse(scheme.replayable(), "a signed timestamp makes replays detectable");
        assertTrue(scheme.providesIdempotencyKey());
    }

    @Test
    @DisplayName("a rotation window with several signatures still verifies on the matching one")
    void standardWebhooksAcceptsMultipleSignatures() {
        StandardWebhooksScheme scheme = new StandardWebhooksScheme();
        String deliveryId = "msg_456";
        long timestamp = Instant.now().getEpochSecond();
        String valid = "v1," + Hmac.base64(Hmac.sha256(
                Hmac.decodeSecret(SECRET),
                (deliveryId + "." + timestamp + "." + BODY).getBytes(StandardCharsets.UTF_8)));

        Headers headers = new Headers();
        headers.add("webhook-id", deliveryId);
        headers.add("webhook-timestamp", String.valueOf(timestamp));
        headers.add("webhook-signature", "v1,c29tZXRoaW5nRWxzZQ== " + valid);

        assertTrue(scheme.verify(deliveryWith(headers), SECRET).verified());
    }

    @Test
    @DisplayName("body only HMAC verifies but is replayable and carries no idempotency key")
    void rawBodyHmacIsReplayable() {
        RawBodyHmacScheme scheme = RawBodyHmacScheme.apicurio();
        String signature = Hmac.hex(Hmac.sha256(
                SECRET.getBytes(StandardCharsets.UTF_8), BODY.getBytes(StandardCharsets.UTF_8)));

        Headers headers = new Headers();
        headers.add("X-Registry-Signature", signature);
        Delivery delivery = deliveryWith(headers);

        assertTrue(scheme.detect(delivery));
        assertTrue(scheme.verify(delivery, SECRET).verified());
        assertTrue(scheme.replayable(), "no timestamp is signed, so a capture replays forever");
        assertFalse(scheme.providesIdempotencyKey());
    }

    @Test
    @DisplayName("a base64 encoded body signature verifies too, since the encoding is not standardised")
    void rawBodyHmacAcceptsBase64() {
        RawBodyHmacScheme scheme = RawBodyHmacScheme.apicurio();
        String signature = Hmac.base64(Hmac.sha256(
                SECRET.getBytes(StandardCharsets.UTF_8), BODY.getBytes(StandardCharsets.UTF_8)));

        Headers headers = new Headers();
        headers.add("X-Registry-Signature", signature);

        assertTrue(scheme.verify(deliveryWith(headers), SECRET).verified());
    }

    @Test
    @DisplayName("a wrong secret is rejected")
    void wrongSecretFails() {
        RawBodyHmacScheme scheme = RawBodyHmacScheme.apicurio();
        Headers headers = new Headers();
        headers.add("X-Registry-Signature", Hmac.hex(Hmac.sha256(
                "the-wrong-secret".getBytes(StandardCharsets.UTF_8), BODY.getBytes(StandardCharsets.UTF_8))));

        var result = scheme.verify(deliveryWith(headers), SECRET);
        assertTrue(result.present());
        assertFalse(result.verified());
    }

    @Test
    @DisplayName("Stripe signs the timestamp with the body but gives no idempotency key")
    void stripeRoundTrip() {
        StripeScheme scheme = new StripeScheme();
        long timestamp = Instant.now().getEpochSecond();
        String signature = Hmac.hex(Hmac.sha256(
                SECRET.getBytes(StandardCharsets.UTF_8),
                (timestamp + "." + BODY).getBytes(StandardCharsets.UTF_8)));

        Headers headers = new Headers();
        headers.add("Stripe-Signature", "t=" + timestamp + ",v1=" + signature);
        Delivery delivery = deliveryWith(headers);

        assertTrue(scheme.verify(delivery, SECRET).verified());
        assertFalse(scheme.replayable());
        assertFalse(scheme.providesIdempotencyKey());
    }

    @Test
    @DisplayName("header lookup ignores case, since producers disagree about it")
    void headerLookupIsCaseInsensitive() {
        Headers headers = new Headers();
        headers.add("Webhook-Signature", "v1,x");
        headers.add("WEBHOOK-TIMESTAMP", "123");

        assertTrue(new StandardWebhooksScheme().detect(deliveryWith(headers)));
        assertEquals("v1,x", headers.first("webhook-signature").orElseThrow());
    }

    @Test
    @DisplayName("the detector picks the scheme from the headers on the wire")
    void detectorIdentifiesScheme() {
        Headers headers = new Headers();
        headers.add("X-Registry-Signature", "deadbeef");

        var detected = SchemeDetector.withDefaults().detect(deliveryWith(headers));
        assertTrue(detected.isPresent());
        assertEquals("raw-body-hmac", detected.get().id());
    }

    @Test
    @DisplayName("an unknown signature header is reported rather than silently missed")
    void detectorReportsUnknownSignatureHeaders() {
        Headers headers = new Headers();
        headers.add("X-Custom-Hmac-Signature", "deadbeef");
        Delivery delivery = deliveryWith(headers);

        SchemeDetector detector = SchemeDetector.withDefaults();
        assertTrue(detector.detect(delivery).isEmpty());
        assertEquals(java.util.List.of("X-Custom-Hmac-Signature"), detector.unclaimedSignatureHeaders(delivery));
    }
}
