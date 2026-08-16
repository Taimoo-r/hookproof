package io.hookproof.verify;

import io.hookproof.receiver.Delivery;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Stripe's signing scheme.
 *
 * <p>Signs {@code {timestamp}.{body}} with HMAC-SHA256, hex encoded, and packs the timestamp and
 * the signature into one {@code Stripe-Signature} header as {@code t=...,v1=...}. Receivers are
 * told to reject anything outside a five minute tolerance, which is the replay defence.
 *
 * <p>Included here as a comparison point rather than something to adopt. It binds a timestamp but
 * no delivery id, so it stops replays without helping a receiver deduplicate.
 *
 * @see <a href="https://docs.stripe.com/webhooks">Stripe webhook documentation</a>
 */
public final class StripeScheme implements SignatureScheme {

    public static final String HEADER = "Stripe-Signature";
    public static final long DEFAULT_TOLERANCE_SECONDS = 300;

    @Override
    public String id() {
        return "stripe";
    }

    @Override
    public String displayName() {
        return "Stripe";
    }

    @Override
    public String reference() {
        return "https://docs.stripe.com/webhooks";
    }

    @Override
    public boolean detect(Delivery delivery) {
        return delivery.headers().has(HEADER);
    }

    @Override
    public Set<Component> signedComponents() {
        return Set.of(Component.BODY, Component.TIMESTAMP);
    }

    @Override
    public Result verify(Delivery delivery, String secret) {
        Optional<String> raw = delivery.headers().first(HEADER);
        if (raw.isEmpty()) {
            return Result.absent("no " + HEADER + " header");
        }

        Map<String, String> parts = parse(raw.get());
        String timestamp = parts.get("t");
        String v1 = parts.get("v1");
        if (timestamp == null || v1 == null) {
            return Result.bad(HEADER + " present but missing t= or v1=");
        }

        String toSign = timestamp + "." + delivery.bodyAsString();
        String expected = Hmac.hex(
                Hmac.sha256(secret.getBytes(StandardCharsets.UTF_8), toSign.getBytes(StandardCharsets.UTF_8)));

        return Hmac.constantTimeEquals(v1, expected)
                ? Result.good("verified over {timestamp}.{body}")
                : Result.bad("v1 signature did not match");
    }

    private static Map<String, String> parse(String header) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : header.split(",")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
            }
        }
        return out;
    }
}
