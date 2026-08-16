package io.hookproof.suite;

import io.hookproof.drivers.ReferenceProducerDriver;
import io.hookproof.reference.Policy;
import io.hookproof.suite.checks.CloudEventsStructureCheck;
import io.hookproof.suite.checks.HonoursRetryAfterCheck;
import io.hookproof.suite.checks.IdempotencyKeyCheck;
import io.hookproof.suite.checks.ReplayProtectionCheck;
import io.hookproof.suite.checks.RetriesOnTimeoutCheck;
import io.hookproof.suite.checks.RetriesOn429Check;
import io.hookproof.suite.checks.RetriesOn5xxCheck;
import io.hookproof.suite.checks.SignaturePresentCheck;
import io.hookproof.suite.checks.SignatureVerifiesCheck;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The suite's own test: does it actually discriminate.
 *
 * <p>A conformance suite that has only ever run against one target is untrustworthy, because a
 * failing check and a broken check look identical from the outside. So the same checks run against
 * two engines that differ on exactly the axes being measured, and each check has to agree with what
 * was configured. If a check reports a defect the reference engine does not have, or misses one it
 * does, this test fails and the finding is a tool bug rather than a producer bug.
 *
 * <p>Backoffs are shortened so the suite finishes in seconds. Nothing else is changed.
 */
class ConformanceDiscriminationTest {

    private static final long FAST_BACKOFF_MILLIS = 300;

    private static final SuiteConfig FAST = SuiteConfig.defaults()
            .withQuietPeriod(Duration.ofMillis(1_800))
            .withMaxWait(Duration.ofSeconds(30));

    private static final List<Check> CHECKS = List.of(
            new SignaturePresentCheck(),
            new SignatureVerifiesCheck(),
            new ReplayProtectionCheck(),
            new CloudEventsStructureCheck(),
            new IdempotencyKeyCheck(),
            new RetriesOn5xxCheck(),
            new RetriesOn429Check());

    private static Map<String, CheckResult.Outcome> run(String name, Policy policy) throws Exception {
        return run(name, policy, CHECKS);
    }

    private static Map<String, CheckResult.Outcome> run(String name, Policy policy, List<Check> checks)
            throws Exception {
        Policy fast = policy.withBaseBackoffMillis(FAST_BACKOFF_MILLIS).withMaxAttempts(6);
        try (var driver = new ReferenceProducerDriver(name, "test policy", fast)) {
            ConformanceReport report = new ConformanceRunner(checks, false).run(driver, FAST);
            Map<String, CheckResult.Outcome> outcomes = new LinkedHashMap<>();
            for (CheckResult result : report.results()) {
                outcomes.put(result.checkId(), result.outcome());
            }
            return outcomes;
        }
    }

    @Test
    @DisplayName("the engine modelling the proposal's design fails exactly the checks it should")
    void sliceMimicFailsOnReplayOnly() throws Exception {
        Map<String, CheckResult.Outcome> outcomes = run("slice-mimic", Policy.sliceMimic());

        // Signs the body only, so a capture replays forever. This is its one outright failure.
        assertEquals(CheckResult.Outcome.FAIL, outcomes.get("replay-protection"));

        // It does retry a rate limited receiver. The weakness is subtler and lives in
        // honours-retry-after, which is exercised separately because it is slow.
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("retries-on-429"));

        // Everything else about it is sound, and the suite has to say so.
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("signature-present"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("signature-verifies"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("cloudevents-structure"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("retries-on-5xx"));
        // The CloudEvents id is stable across retries and the body is signed, which is a
        // perfectly good idempotency key even without a dedicated header.
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("idempotency-key"));
    }

    @Test
    @DisplayName("applying the published conventions turns both failures into passes")
    void recommendedPolicyPassesEverything() throws Exception {
        Map<String, CheckResult.Outcome> outcomes = run("recommended", Policy.recommended());

        assertEquals(CheckResult.Outcome.PASS, outcomes.get("replay-protection"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("retries-on-429"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("signature-present"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("signature-verifies"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("cloudevents-structure"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("retries-on-5xx"));
        assertEquals(CheckResult.Outcome.PASS, outcomes.get("idempotency-key"));
    }

    /**
     * The idempotency check grades on a ladder rather than a boolean, so all three rungs are
     * exercised. The producer regenerates its CloudEvents id on every attempt in each case, and
     * what changes is whether anything else stable and trustworthy is left for a receiver to use.
     */
    @Test
    @DisplayName("a signed delivery id still counts even when the event id churns")
    void creditsSignedDeliveryIdDespiteUnstableEventId() throws Exception {
        // Standard Webhooks keeps webhook-id constant across retries and signs it, which is
        // precisely the key a receiver needs. The churning event id does not take that away.
        Map<String, CheckResult.Outcome> outcomes = run(
                "unstable-event-id", Policy.recommended().withRegenerateEventIdPerAttempt(true));

        assertEquals(CheckResult.Outcome.PASS, outcomes.get("idempotency-key"));
    }

    @Test
    @DisplayName("a stable identifier outside the signed material is a warning, not a pass")
    void warnsWhenTheOnlyStableIdIsUnsigned() throws Exception {
        // Body only HMAC signs nothing but the body, and the body's id now changes per attempt.
        // The X-Registry-Delivery-Id header is stable but unauthenticated, so it cannot be trusted.
        Map<String, CheckResult.Outcome> outcomes = run(
                "unsigned-id-header", Policy.sliceMimic().withRegenerateEventIdPerAttempt(true));

        assertEquals(CheckResult.Outcome.WARN, outcomes.get("idempotency-key"));
    }

    @Test
    @DisplayName("with nothing stable anywhere, deduplication is impossible and the check says so")
    void failsWhenNoStableIdentifierExists() throws Exception {
        Map<String, CheckResult.Outcome> outcomes = run(
                "no-id-at-all",
                Policy.recommended()
                        .withSigning(Policy.Signing.NONE)
                        .withRegenerateEventIdPerAttempt(true));

        assertEquals(CheckResult.Outcome.FAIL, outcomes.get("idempotency-key"));
    }

    /**
     * These two checks induce a delay themselves, so the adaptive settle has no gap history to
     * widen from and the floor has to cover the induced delay explicitly. Both silently reported
     * the opposite of the truth when that floor was left at the default, so both are pinned here.
     */
    @Test
    @DisplayName("Retry-After is seen to be honoured, which needs a floor longer than the delay requested")
    void detectsHonouredRetryAfter() throws Exception {
        Map<String, CheckResult.Outcome> outcomes = run(
                "honours-retry-after", Policy.recommended(), List.of(new HonoursRetryAfterCheck()));

        assertEquals(CheckResult.Outcome.PASS, outcomes.get("honours-retry-after"));
    }

    @Test
    @DisplayName("an engine that retries 429 but ignores the delay it was given is caught")
    void detectsIgnoredRetryAfter() throws Exception {
        Map<String, CheckResult.Outcome> outcomes = run(
                "ignores-retry-after", Policy.sliceMimic(), List.of(new HonoursRetryAfterCheck()));

        assertEquals(CheckResult.Outcome.WARN, outcomes.get("honours-retry-after"));
    }

    @Test
    @DisplayName("an unanswered request is seen to be retried, which needs a floor longer than the hold")
    void detectsRetryAfterTimeout() throws Exception {
        Map<String, CheckResult.Outcome> outcomes = run(
                "timeout-retry", Policy.recommended(), List.of(new RetriesOnTimeoutCheck()));

        assertEquals(CheckResult.Outcome.PASS, outcomes.get("retries-on-timeout"));
    }

    @Test
    @DisplayName("an unsigned producer is caught rather than passed over")
    void detectsMissingSignature() throws Exception {
        Map<String, CheckResult.Outcome> outcomes = run(
                "unsigned", Policy.recommended().withSigning(Policy.Signing.NONE));

        assertEquals(CheckResult.Outcome.FAIL, outcomes.get("signature-present"));
        assertEquals(CheckResult.Outcome.NOT_APPLICABLE, outcomes.get("signature-verifies"));
    }
}
