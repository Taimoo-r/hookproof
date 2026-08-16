package io.hookproof.receiver;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * One HTTP request that arrived at the receiver.
 *
 * <p>The body is kept as raw bytes on purpose. Every signature scheme in use signs the exact bytes
 * on the wire, so decoding to a String and re encoding would break verification the moment a
 * producer emits non ASCII content or differs from us on JSON whitespace.
 */
public record Delivery(
        long sequence,
        String method,
        String path,
        Headers headers,
        byte[] body,
        long receivedAtEpochMillis,
        long receivedAtNanos,
        int remotePort,
        boolean reusedConnection) {

    public String bodyAsString() {
        return new String(body, StandardCharsets.UTF_8);
    }

    public Optional<String> header(String name) {
        return headers.first(name);
    }

    public String describe() {
        return "#%d %s %s (%d bytes)".formatted(sequence, method, path, body.length);
    }
}
