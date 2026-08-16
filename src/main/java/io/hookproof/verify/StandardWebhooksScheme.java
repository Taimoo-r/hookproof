package io.hookproof.verify;

import io.hookproof.receiver.Delivery;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;

/**
 * The Standard Webhooks signing scheme.
 *
 * <p>Signs {@code {id}.{timestamp}.{body}} with HMAC-SHA256 and sends the result base64 encoded
 * behind a {@code v1,} version tag. The header can carry several space separated signatures at
 * once, which is how a secret is rotated without an outage.
 *
 * @see <a href="https://github.com/standard-webhooks/standard-webhooks">standard-webhooks</a>
 */
public final class StandardWebhooksScheme implements SignatureScheme {

    public static final String ID_HEADER = "webhook-id";
    public static final String TIMESTAMP_HEADER = "webhook-timestamp";
    public static final String SIGNATURE_HEADER = "webhook-signature";

    /** The tolerance the spec recommends, in seconds. */
    public static final long RECOMMENDED_TOLERANCE_SECONDS = 300;

    @Override
    public String id() {
        return "standard-webhooks";
    }

    @Override
    public String displayName() {
        return "Standard Webhooks";
    }

    @Override
    public String reference() {
        return "https://github.com/standard-webhooks/standard-webhooks";
    }

    @Override
    public boolean detect(Delivery delivery) {
        return delivery.headers().has(SIGNATURE_HEADER) && delivery.headers().has(TIMESTAMP_HEADER);
    }

    @Override
    public Set<Component> signedComponents() {
        return Set.of(Component.BODY, Component.TIMESTAMP, Component.DELIVERY_ID);
    }

    @Override
    public Result verify(Delivery delivery, String secret) {
        Optional<String> id = delivery.headers().first(ID_HEADER);
        Optional<String> timestamp = delivery.headers().first(TIMESTAMP_HEADER);
        Optional<String> signature = delivery.headers().first(SIGNATURE_HEADER);

        if (id.isEmpty() || timestamp.isEmpty() || signature.isEmpty()) {
            return Result.absent("missing one of %s, %s, %s".formatted(ID_HEADER, TIMESTAMP_HEADER, SIGNATURE_HEADER));
        }

        String toSign = id.get() + "." + timestamp.get() + "." + delivery.bodyAsString();
        String expected = "v1," + Hmac.base64(
                Hmac.sha256(Hmac.decodeSecret(secret), toSign.getBytes(StandardCharsets.UTF_8)));

        for (String candidate : signature.get().split("\\s+")) {
            if (Hmac.constantTimeEquals(candidate, expected)) {
                return Result.good("verified over {id}.{timestamp}.{body}");
            }
        }
        return Result.bad("signature present but none of the %d candidates matched"
                .formatted(signature.get().split("\\s+").length));
    }

    /** Seconds between the signed timestamp and now, or empty if there is no usable timestamp. */
    public Optional<Long> ageSeconds(Delivery delivery, long nowEpochSeconds) {
        return delivery.headers().first(TIMESTAMP_HEADER).flatMap(raw -> {
            try {
                return Optional.of(nowEpochSeconds - Long.parseLong(raw.trim()));
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        });
    }
}
