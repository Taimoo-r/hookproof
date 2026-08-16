package io.hookproof.receiver;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the receiver should do with a connection once a request has arrived.
 *
 * <p>Several of these cannot be expressed through a normal HTTP server API, which is why this
 * project talks to sockets directly. {@link ResetMidBody} in particular is the one that catches
 * producers which treat "I got some bytes" as "the delivery succeeded".
 */
public sealed interface Reaction {

    /** Send a normal response. */
    record Respond(int status, Map<String, String> headers, String body) implements Reaction {
        public Respond(int status) {
            this(status, new LinkedHashMap<>(), "");
        }

        public Respond withHeader(String name, String value) {
            Map<String, String> copy = new LinkedHashMap<>(headers);
            copy.put(name, value);
            return new Respond(status, copy, body);
        }
    }

    /** Wait, then send a normal response. Used to probe the producer's read timeout. */
    record RespondAfter(long delayMillis, Respond response) implements Reaction {}

    /** Hold the connection open and never write a byte, then close. A pure timeout. */
    record HoldOpen(long holdMillis) implements Reaction {}

    /** Read the request, then close the connection cleanly without responding at all. */
    record CloseWithoutResponse() implements Reaction {}

    /** Abort the connection with a TCP reset before any response byte is written. */
    record ResetBeforeResponse() implements Reaction {}

    /**
     * Write the status line, headers and the first {@code bytesBeforeReset} bytes of the body,
     * then abort with a TCP reset. A producer that has already seen "200 OK" may wrongly record
     * this as delivered.
     */
    record ResetMidBody(int bytesBeforeReset, Respond response) implements Reaction {}

    /** Trickle the response out slowly to probe how patient the producer is. */
    record DripBody(int chunkSize, long delayPerChunkMillis, Respond response) implements Reaction {}

    /** Write arbitrary bytes that are not a valid HTTP response. */
    record Malformed(byte[] rawBytes) implements Reaction {}

    static Respond ok() {
        return new Respond(200, new LinkedHashMap<>(), "{\"ok\":true}");
    }

    static Respond noContent() {
        return new Respond(204);
    }

    static Respond status(int status) {
        return new Respond(status);
    }
}
