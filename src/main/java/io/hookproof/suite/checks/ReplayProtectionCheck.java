package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;
import io.hookproof.verify.SignatureScheme;

/**
 * Can a captured delivery be replayed forever.
 *
 * <p>This is a property of the signed material rather than something that has to be caught in the
 * act. If the signature covers only the body, then the same bytes verify today and next year, and
 * a receiver has nothing to reject them with. The check confirms it empirically by re verifying a
 * captured request out of band, which is exactly what an attacker replaying it would rely on.
 */
public final class ReplayProtectionCheck implements Check {

    @Override
    public String id() {
        return "replay-protection";
    }

    @Override
    public String question() {
        return "Can a captured delivery be replayed and still verify?";
    }

    @Override
    public String rationale() {
        return "Without a signed timestamp, anyone who captures one request can resend it indefinitely.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.alwaysAccept(), 1);
        var result = CheckResult.of(this);

        if (!run.deliveredAtLeastOnce()) {
            return result.inconclusive("no delivery arrived");
        }

        var delivery = run.first().orElseThrow();
        var maybeScheme = ctx.detector().detect(delivery);
        if (maybeScheme.isEmpty()) {
            return result.notApplicable("no recognised signing scheme");
        }

        SignatureScheme scheme = maybeScheme.get();
        String covered = scheme.signedComponents().stream()
                .map(component -> component.name().toLowerCase(java.util.Locale.ROOT))
                .sorted()
                .collect(java.util.stream.Collectors.joining(", "));

        result.evidence("scheme: %s", scheme.displayName())
                .evidence("signed material covers: %s", covered);

        if (!scheme.replayable()) {
            return result
                    .evidence("a receiver can bound acceptance with the signed timestamp")
                    .pass("signed timestamp present, replays are detectable");
        }

        // Demonstrate rather than assert. The captured request is re verified out of band, which is
        // the same operation a receiver would perform on a replayed copy.
        var replayed = scheme.verify(delivery, ctx.config().secret());
        result.evidence("captured request re verified out of band: %s",
                replayed.verified() ? "still valid" : "no longer valid");

        if (replayed.verified()) {
            return result
                    .evidence("no timestamp in the signed material, so no tolerance window is possible")
                    .fail("a captured delivery replays indefinitely, the signature covers "
                            + covered + " only");
        }

        return result.inconclusive("signature did not re verify, so replay could not be demonstrated");
    }
}
