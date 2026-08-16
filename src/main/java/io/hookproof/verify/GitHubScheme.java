package io.hookproof.verify;

import io.hookproof.receiver.Delivery;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;

/**
 * GitHub's signing scheme, {@code X-Hub-Signature-256: sha256=<hex>} over the body.
 *
 * <p>Worth listing separately from the generic body only scheme because of what GitHub pairs it
 * with. There is a stable {@code X-GitHub-Delivery} identifier on every request, kept the same
 * across a redelivery, so receivers get a deduplication key even though it sits outside the signed
 * material. It is a reasonable trade for a platform that does not retry automatically, and a poor
 * one for an engine that promises at-least-once.
 *
 * @see <a href="https://docs.github.com/en/webhooks">GitHub webhook documentation</a>
 */
public final class GitHubScheme implements SignatureScheme {

    public static final String HEADER = "X-Hub-Signature-256";
    public static final String DELIVERY_ID_HEADER = "X-GitHub-Delivery";

    @Override
    public String id() {
        return "github";
    }

    @Override
    public String displayName() {
        return "GitHub (X-Hub-Signature-256)";
    }

    @Override
    public String reference() {
        return "https://docs.github.com/en/webhooks";
    }

    @Override
    public boolean detect(Delivery delivery) {
        return delivery.headers().has(HEADER);
    }

    @Override
    public Set<Component> signedComponents() {
        return Set.of(Component.BODY);
    }

    @Override
    public Result verify(Delivery delivery, String secret) {
        Optional<String> raw = delivery.headers().first(HEADER);
        if (raw.isEmpty()) {
            return Result.absent("no " + HEADER + " header");
        }
        String presented = raw.get().trim();
        if (!presented.startsWith("sha256=")) {
            return Result.bad(HEADER + " is not in sha256=<hex> form");
        }
        String expected = "sha256=" + Hmac.hex(
                Hmac.sha256(secret.getBytes(StandardCharsets.UTF_8), delivery.body()));
        return Hmac.constantTimeEquals(presented, expected)
                ? Result.good("verified over {body}")
                : Result.bad("signature did not match");
    }
}
