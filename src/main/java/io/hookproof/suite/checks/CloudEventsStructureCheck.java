package io.hookproof.suite.checks;

import io.hookproof.receiver.Scenarios;
import io.hookproof.suite.Check;
import io.hookproof.suite.CheckResult;
import io.hookproof.suite.CloudEventView;
import io.hookproof.suite.ProbeContext;
import io.hookproof.suite.ProbeRun;

/** Is the payload a well formed CloudEvent, and in which transport mode. */
public final class CloudEventsStructureCheck implements Check {

    @Override
    public String id() {
        return "cloudevents-structure";
    }

    @Override
    public String question() {
        return "Is the payload a valid CloudEvent, and which HTTP mode is used?";
    }

    @Override
    public String rationale() {
        return "The whole point of a standard envelope is that consumers can use off the shelf tooling.";
    }

    @Override
    public CheckResult run(ProbeContext ctx) throws Exception {
        ProbeRun run = ctx.probe(Scenarios.alwaysAccept(), 1);
        var result = CheckResult.of(this);

        if (!run.deliveredAtLeastOnce()) {
            return result.inconclusive("no delivery arrived");
        }

        var delivery = run.first().orElseThrow();
        var view = CloudEventView.of(delivery);
        result.evidence("content type: %s", delivery.header("Content-Type").orElse("(absent)"))
                .evidence("mode: %s", view.mode());

        if (!view.isCloudEvent()) {
            return result.fail("payload is not a CloudEvent, " + view.parseError().orElse("no specversion found"));
        }

        var missing = view.missingRequiredAttributes();
        result.evidence("attributes: %s", String.join(", ", view.attributes().keySet()));

        if (!missing.isEmpty()) {
            return result.fail("CloudEvent is missing required attributes: " + String.join(", ", missing));
        }

        String specVersion = view.attribute("specversion").orElse("?");
        if (!"1.0".equals(specVersion)) {
            return result.warn("CloudEvent declares specversion %s rather than 1.0".formatted(specVersion));
        }

        return result.pass("valid CloudEvents 1.0 in %s mode, type %s"
                .formatted(view.mode().toString().toLowerCase(java.util.Locale.ROOT),
                        view.attribute("type").orElse("?")));
    }
}
