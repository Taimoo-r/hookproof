package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/** Is anything signed at all, and can the scheme be recognised. */
public final class SignaturePresentCheck implements Check {

    @Override
    public String id() {
        return "signature-present";
    }

    @Override
    public String question() {
        return "Is the delivery signed with a recognisable scheme?";
    }

    @Override
    public String rationale() {
        return "An unsigned webhook can be forged by anyone who learns the endpoint URL.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.alwaysAccept(), 1);
        var result = CheckResult.of(this);

        if (!run.deliveredAtLeastOnce()) {
            return result.inconclusive("no delivery arrived, so nothing could be inspected");
        }

        var delivery = run.first().orElseThrow();
        var scheme = ctx.detector().detect(delivery);

        if (scheme.isPresent()) {
            return result
                    .evidence("headers sent: %s", String.join(", ", delivery.headers().names()))
                    .pass("signed using " + scheme.get().displayName());
        }

        var unclaimed = ctx.detector().unclaimedSignatureHeaders(delivery);
        if (!unclaimed.isEmpty()) {
            return result
                    .evidence("unrecognised signature headers: %s", String.join(", ", unclaimed))
                    .warn("a signature header is present but matches no known scheme, "
                            + "rerun with --signature-header to verify it");
        }

        return result
                .evidence("headers sent: %s", String.join(", ", delivery.headers().names()))
                .fail("no signature header of any kind, deliveries are unauthenticated");
    }
}
