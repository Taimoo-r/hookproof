package io.hookproof.suite;

import java.time.Duration;

/**
 * Timing and identity settings for a suite run.
 *
 * <p>{@code quietPeriod} is a floor, not a fixed wait. A probe ends when the expected number of
 * attempts has arrived and stayed quiet briefly, or failing that when the silence exceeds a
 * multiple of the largest gap already seen. That adaptive rule replaced a fixed period, which had
 * produced a fabricated finding: a three and a half second wait against an engine whose fourth
 * backoff step was four seconds reported "gave up after 3 attempts" about a correct producer.
 *
 * <p>So this value only needs to be long enough to cover an engine with no measurable backoff at
 * all. Raising it makes every probe slower without making any of them more accurate.
 */
public record SuiteConfig(
        String secret,
        String customSignatureHeader,
        Duration quietPeriod,
        Duration maxWait,
        int expectedMaxAttempts) {

    public static SuiteConfig defaults() {
        return new SuiteConfig(
                "hookproof-test-secret",
                null,
                Duration.ofMillis(3_000),
                Duration.ofSeconds(90),
                8);
    }

    public SuiteConfig withSecret(String value) {
        return new SuiteConfig(value, customSignatureHeader, quietPeriod, maxWait, expectedMaxAttempts);
    }

    public SuiteConfig withCustomSignatureHeader(String value) {
        return new SuiteConfig(secret, value, quietPeriod, maxWait, expectedMaxAttempts);
    }

    public SuiteConfig withQuietPeriod(Duration value) {
        return new SuiteConfig(secret, customSignatureHeader, value, maxWait, expectedMaxAttempts);
    }

    public SuiteConfig withMaxWait(Duration value) {
        return new SuiteConfig(secret, customSignatureHeader, quietPeriod, value, expectedMaxAttempts);
    }

    public SuiteConfig withExpectedMaxAttempts(int value) {
        return new SuiteConfig(secret, customSignatureHeader, quietPeriod, maxWait, value);
    }
}
