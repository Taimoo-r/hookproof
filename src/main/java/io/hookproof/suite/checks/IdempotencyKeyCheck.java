package io.hookproof.suite.checks;

import io.hookproof.receiver.Delivery;
import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.CloudEventView;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;
import io.hookproof.verify.SignatureScheme;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Does a receiver get a trustworthy key it can deduplicate on.
 *
 * <p>At-least-once delivery makes duplicates a promise, so this is not optional. What counts is an
 * identifier that stays the same across every attempt at the same event and sits inside the signed
 * material, since an unsigned one can be altered by anyone in the path.
 *
 * <p>A CloudEvents producer usually gets this right without a dedicated header: the event {@code id}
 * lives in the body, and the body is signed. That is a correct design and the check credits it.
 */
public final class IdempotencyKeyCheck implements Check {

    private static final int REJECTIONS = 2;

    @Override
    public String id() {
        return "idempotency-key";
    }

    @Override
    public String question() {
        return "Do retries carry a stable, signed identifier a receiver can deduplicate on?";
    }

    @Override
    public String rationale() {
        return "At-least-once means duplicates will happen, so receivers need a key they can trust.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.rejectThenAccept(REJECTIONS, 500), REJECTIONS + 1);
        var result = CheckResult.of(this);

        if (run.attempts() < 2) {
            return result.inconclusive(
                    "only %d attempt(s) observed, cannot compare identifiers across retries".formatted(run.attempts()));
        }
        result.evidence("%d attempts observed", run.attempts());

        Delivery firstDelivery = run.deliveries().get(0);
        var scheme = ctx.detector().detect(firstDelivery);
        boolean bodyIsSigned = scheme
                .map(s -> s.signedComponents().contains(SignatureScheme.Component.BODY))
                .orElse(false);

        // A CloudEvents id in a signed body is a signed idempotency key.
        List<String> eventIds = run.deliveries().stream()
                .map(d -> CloudEventView.of(d).eventId().orElse(null))
                .toList();
        boolean eventIdStable = eventIds.stream().allMatch(id -> id != null && id.equals(eventIds.get(0)));

        if (eventIdStable) {
            result.evidence("CloudEvents id stable across attempts: %s", eventIds.get(0));
            if (bodyIsSigned) {
                return result.pass("the CloudEvents id is constant across retries and the body is signed");
            }
            result.evidence("the body is not covered by any signature, so the id is not authenticated");
        } else if (eventIds.stream().anyMatch(java.util.Objects::nonNull)) {
            result.evidence("CloudEvents id CHANGED between attempts: %s", eventIds);
        }

        if (scheme.map(SignatureScheme::providesIdempotencyKey).orElse(false)) {
            return result.pass("the signing scheme carries a signed delivery id");
        }

        List<String> stableIdHeaders = stableIdentifierHeaders(run.deliveries());
        if (!stableIdHeaders.isEmpty()) {
            result.evidence("stable identifier headers, not signed: %s", String.join(", ", stableIdHeaders));
            return result.warn("a stable identifier is sent but sits outside the signed material, "
                    + "so a receiver cannot trust it");
        }

        if (eventIds.stream().anyMatch(java.util.Objects::nonNull) && !eventIdStable) {
            return result.fail("the event identifier changes on every attempt, "
                    + "so a receiver has no way to recognise a duplicate");
        }

        return result.fail("no stable identifier of any kind across retries, deduplication is impossible");
    }

    /** Header names present on every attempt with an identical value, whose name suggests an id. */
    private static List<String> stableIdentifierHeaders(List<Delivery> deliveries) {
        Delivery first = deliveries.get(0);
        Set<String> candidates = new LinkedHashSet<>();
        for (String name : first.headers().names()) {
            String lower = name.toLowerCase(Locale.ROOT);
            boolean looksLikeId = lower.endsWith("-id") || lower.contains("delivery") || lower.contains("idempotency");
            boolean isBoring = lower.startsWith("content-") || lower.equals("connection") || lower.equals("host");
            if (looksLikeId && !isBoring) {
                candidates.add(name);
            }
        }

        List<String> stable = new ArrayList<>();
        for (String name : candidates) {
            String expected = first.headers().first(name).orElse(null);
            if (expected == null) {
                continue;
            }
            boolean sameEverywhere = deliveries.stream()
                    .allMatch(d -> expected.equals(d.headers().first(name).orElse(null)));
            if (sameEverywhere) {
                stable.add(name);
            }
        }
        return stable;
    }
}
