package io.hookproof.verify;

import io.hookproof.receiver.Delivery;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;

/**
 * HMAC-SHA256 over the request body and nothing else, in a single configurable header.
 *
 * <p>This is the scheme Apicurio Registry's webhook slice currently uses, as
 * {@code X-Registry-Signature}, and it is the most common thing people write when they roll their
 * own. It authenticates the payload correctly. What it cannot do is stop a replay, because the
 * signed material is identical every time the same body is sent, so a captured request stays valid
 * forever and a receiver has no signed identifier to deduplicate on.
 *
 * <p>The encoding of the signature value is not standardised across implementations, so both hex
 * and base64 are accepted, with or without an algorithm prefix. Being generous here matters: a
 * verifier that only understood hex would report "signature did not match" against a perfectly
 * correct base64 producer, and that false finding is worse than no finding.
 */
public final class RawBodyHmacScheme implements SignatureScheme {

    public static final String APICURIO_HEADER = "X-Registry-Signature";

    private final String headerName;

    public RawBodyHmacScheme(String headerName) {
        this.headerName = headerName;
    }

    public static RawBodyHmacScheme apicurio() {
        return new RawBodyHmacScheme(APICURIO_HEADER);
    }

    @Override
    public String id() {
        return "raw-body-hmac";
    }

    @Override
    public String displayName() {
        return "HMAC-SHA256 over body only (" + headerName + ")";
    }

    @Override
    public String reference() {
        return "no published spec, bespoke to the producer";
    }

    @Override
    public boolean detect(Delivery delivery) {
        return delivery.headers().has(headerName);
    }

    @Override
    public Set<Component> signedComponents() {
        return Set.of(Component.BODY);
    }

    @Override
    public Result verify(Delivery delivery, String secret) {
        Optional<String> raw = delivery.headers().first(headerName);
        if (raw.isEmpty()) {
            return Result.absent("no " + headerName + " header");
        }

        byte[] mac = Hmac.sha256(secret.getBytes(StandardCharsets.UTF_8), delivery.body());
        String presented = stripPrefix(raw.get().trim());

        if (Hmac.constantTimeEquals(presented, Hmac.hex(mac))) {
            return Result.good("verified over {body}, hex encoded");
        }
        if (Hmac.constantTimeEquals(presented, Hmac.base64(mac))) {
            return Result.good("verified over {body}, base64 encoded");
        }
        return Result.bad("signature did not match in either hex or base64");
    }

    private static String stripPrefix(String value) {
        int eq = value.indexOf('=');
        // "sha256=abc..." carries a prefix, but a bare base64 value can also end in '='.
        if (eq > 0 && eq < 12 && value.substring(0, eq).matches("(?i)sha256|hmac-sha256|v1")) {
            return value.substring(eq + 1);
        }
        return value;
    }
}
