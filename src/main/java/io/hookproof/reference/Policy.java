package io.hookproof.reference;

import java.time.Duration;

/**
 * The behaviour knobs of the reference delivery engine.
 *
 * <p>Two presets matter. {@link #sliceMimic()} models the design described in the Apicurio Registry
 * webhook proposal, so the suite can be exercised against something shaped like the real target
 * before the real target is available. {@link #recommended()} is the same engine with the published
 * conventions applied. Running both and diffing the reports is the fastest way to see what the
 * conventions actually buy.
 *
 * <p>The mimic is a model built from a written design, not a measurement of the real code. Anything
 * it reports is a prediction to be confirmed by pointing the suite at a running registry.
 */
public record Policy(
        Signing signing,
        boolean retryOn429,
        boolean honourRetryAfter,
        boolean jitter,
        boolean regenerateEventIdPerAttempt,
        int maxAttempts,
        long baseBackoffMillis,
        double backoffMultiplier,
        long maxBackoffMillis,
        Duration requestTimeout) {

    public enum Signing {
        /** No signature at all. */
        NONE,
        /** HMAC-SHA256 over the body, in X-Registry-Signature. What the slice does today. */
        BODY_ONLY_HMAC,
        /** Standard Webhooks: id, timestamp and body signed, three headers. */
        STANDARD_WEBHOOKS
    }

    /**
     * Models the delivery engine described in the proposal: body only HMAC, 1/2/4/8 second
     * exponential backoff with no jitter, 429 retried, and {@code Retry-After} ignored.
     *
     * <p>An earlier version of this preset had 429 treated as permanent, which is the usual shape of
     * this bug and was a reasonable guess from the outside. It was wrong about this engine. The real
     * one retries 408, 429 and 5xx, and its actual weakness is finer: it retries a rate limited
     * receiver on its own schedule instead of the one the receiver asked for. Guessing at a defect
     * and finding a different one is a good argument for measuring rather than modelling.
     */
    public static Policy sliceMimic() {
        return new Policy(
                Signing.BODY_ONLY_HMAC,
                true,
                false,
                false,
                false,
                5,
                1_000,
                2.0,
                300_000,
                Duration.ofSeconds(10));
    }

    /** The same engine with the conventions from the published schemes applied. */
    public static Policy recommended() {
        return new Policy(
                Signing.STANDARD_WEBHOOKS,
                true,
                true,
                true,
                false,
                8,
                1_000,
                2.0,
                60_000,
                Duration.ofSeconds(10));
    }

    /** Backoff for the attempt that has just failed, before any jitter or Retry-After. */
    public long backoffFor(int completedAttempts) {
        double raw = baseBackoffMillis * Math.pow(backoffMultiplier, Math.max(0, completedAttempts - 1));
        return (long) Math.min(raw, maxBackoffMillis);
    }

    public Policy withSigning(Signing value) {
        return new Policy(value, retryOn429, honourRetryAfter, jitter, regenerateEventIdPerAttempt,
                maxAttempts, baseBackoffMillis, backoffMultiplier, maxBackoffMillis, requestTimeout);
    }

    public Policy withRetryOn429(boolean value) {
        return new Policy(signing, value, honourRetryAfter, jitter, regenerateEventIdPerAttempt,
                maxAttempts, baseBackoffMillis, backoffMultiplier, maxBackoffMillis, requestTimeout);
    }

    public Policy withJitter(boolean value) {
        return new Policy(signing, retryOn429, honourRetryAfter, value, regenerateEventIdPerAttempt,
                maxAttempts, baseBackoffMillis, backoffMultiplier, maxBackoffMillis, requestTimeout);
    }

    public Policy withRegenerateEventIdPerAttempt(boolean value) {
        return new Policy(signing, retryOn429, honourRetryAfter, jitter, value,
                maxAttempts, baseBackoffMillis, backoffMultiplier, maxBackoffMillis, requestTimeout);
    }

    public Policy withMaxAttempts(int value) {
        return new Policy(signing, retryOn429, honourRetryAfter, jitter, regenerateEventIdPerAttempt,
                value, baseBackoffMillis, backoffMultiplier, maxBackoffMillis, requestTimeout);
    }

    public Policy withBaseBackoffMillis(long value) {
        return new Policy(signing, retryOn429, honourRetryAfter, jitter, regenerateEventIdPerAttempt,
                maxAttempts, value, backoffMultiplier, maxBackoffMillis, requestTimeout);
    }
}
