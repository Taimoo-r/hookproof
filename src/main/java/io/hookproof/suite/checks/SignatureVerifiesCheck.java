package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/** Does the signature actually verify against the secret the subscription was created with. */
public final class SignatureVerifiesCheck implements Check {

    @Override
    public String id() {
        return "signature-verifies";
    }

    @Override
    public String question() {
        return "Does the signature verify with the subscription secret?";
    }

    @Override
    public String rationale() {
        return "A signature that does not verify is worse than none, because receivers learn to skip the check.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.alwaysAccept(), 1);
        var result = CheckResult.of(this);

        if (!run.deliveredAtLeastOnce()) {
            return result.inconclusive("no delivery arrived");
        }

        var delivery = run.first().orElseThrow();
        var scheme = ctx.detector().detect(delivery);
        if (scheme.isEmpty()) {
            return result.notApplicable("no recognised signing scheme to verify");
        }

        var verification = scheme.get().verify(delivery, ctx.config().secret());
        result.evidence("scheme: %s", scheme.get().displayName())
                .evidence("body length: %d bytes", delivery.body().length)
                .evidence("detail: %s", verification.detail());

        return verification.verified()
                ? result.pass("signature verified, " + verification.detail())
                : result.fail("signature did not verify, " + verification.detail());
    }
}
