package io.hookproof.verify;

import io.hookproof.receiver.Delivery;

import java.util.Set;

/**
 * A webhook signing scheme, as seen from the receiving end.
 *
 * <p>The interesting method here is {@link #signedComponents()} rather than {@link #verify}. Any
 * scheme that authenticates the payload will verify. Only a scheme that binds a timestamp into the
 * signed material gives a receiver a way to reject a replayed delivery, and only one that binds an
 * identifier gives it an idempotency key it can trust. Those two facts are structural properties of
 * the scheme, so they can be reported without needing to catch a replay in the act.
 */
public interface SignatureScheme {

    /** The pieces of a request that go into the signature. */
    enum Component {
        /** The raw request body. Every scheme covers this. */
        BODY,
        /** A send timestamp. Without it, a captured delivery replays forever. */
        TIMESTAMP,
        /** A stable per delivery identifier, usable by the receiver for deduplication. */
        DELIVERY_ID
    }

    record Result(boolean present, boolean verified, String detail) {

        public static Result absent(String detail) {
            return new Result(false, false, detail);
        }

        public static Result good(String detail) {
            return new Result(true, true, detail);
        }

        public static Result bad(String detail) {
            return new Result(true, false, detail);
        }
    }

    /** Stable identifier used in reports. */
    String id();

    String displayName();

    /** Where this scheme is defined, for the report footnotes. */
    String reference();

    /** True if the headers on this delivery look like this scheme. */
    boolean detect(Delivery delivery);

    Set<Component> signedComponents();

    Result verify(Delivery delivery, String secret);

    /** True if a captured request can be replayed verbatim and still verify. */
    default boolean replayable() {
        return !signedComponents().contains(Component.TIMESTAMP);
    }

    /** True if the receiver is handed a trustworthy deduplication key. */
    default boolean providesIdempotencyKey() {
        return signedComponents().contains(Component.DELIVERY_ID);
    }
}
