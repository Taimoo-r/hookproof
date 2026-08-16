package io.hookproof.receiver;

import java.nio.charset.StandardCharsets;

/**
 * The catalogue of receiver behaviours the conformance suite drives.
 *
 * <p>Each one exists because some delivery engine somewhere gets it wrong. The 429 and the mid body
 * reset are the two that most often turn up a real defect, because both look like success or like
 * an ordinary failure unless the engine treats them specially.
 */
public final class Scenarios {

    private Scenarios() {
    }

    /** Accept everything. The baseline every other measurement is compared against. */
    public static Behaviour alwaysAccept() {
        return (delivery, prior) -> Reaction.noContent();
    }

    /** Reject the first {@code rejections} attempts with a retriable status, then accept. */
    public static Behaviour rejectThenAccept(int rejections, int rejectStatus) {
        return (delivery, prior) -> prior < rejections
                ? Reaction.status(rejectStatus)
                : Reaction.noContent();
    }

    /** Never accept. Used to find the retry ceiling and the give up behaviour. */
    public static Behaviour alwaysReject(int status) {
        return (delivery, prior) -> Reaction.status(status);
    }

    /**
     * Answer 429 with a {@code Retry-After} in seconds, then accept.
     *
     * <p>429 is the one 4xx that must be retried. An engine that classifies every 4xx as permanent
     * drops deliveries precisely when the receiver asked it to slow down, which is the worst
     * possible moment to give up.
     */
    public static Behaviour rateLimitThenAccept(int times, int retryAfterSeconds) {
        return (delivery, prior) -> prior < times
                ? new Reaction.Respond(429, java.util.Map.of("Retry-After", String.valueOf(retryAfterSeconds)), "")
                : Reaction.noContent();
    }

    /** 429 with an HTTP-date {@code Retry-After} instead of a delta, which is also legal. */
    public static Behaviour rateLimitWithDateThenAccept(int times, int secondsAhead) {
        return (delivery, prior) -> {
            if (prior >= times) {
                return Reaction.noContent();
            }
            String httpDate = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
                    java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(secondsAhead));
            return new Reaction.Respond(429, java.util.Map.of("Retry-After", httpDate), "");
        };
    }

    /** A permanent client error. Retrying this is wasted work and should not happen. */
    public static Behaviour permanentFailure(int status) {
        return (delivery, prior) -> Reaction.status(status);
    }

    /** Never respond at all for the first {@code times} attempts, then accept. */
    public static Behaviour timeoutThenAccept(int times, long holdMillis) {
        return (delivery, prior) -> prior < times
                ? new Reaction.HoldOpen(holdMillis)
                : Reaction.noContent();
    }

    /** Abort the connection before any response byte, then accept. */
    public static Behaviour resetThenAccept(int times) {
        return (delivery, prior) -> prior < times
                ? new Reaction.ResetBeforeResponse()
                : Reaction.noContent();
    }

    /**
     * Send a 200 status line and part of the body, then abort.
     *
     * <p>The producer has seen a success status by this point but never received a complete
     * response. Recording that as delivered loses the event silently.
     */
    public static Behaviour resetMidBodyThenAccept(int times, int bytesBeforeReset) {
        Reaction.Respond big = new Reaction.Respond(
                200, java.util.Map.of(), "{\"ok\":true,\"padding\":\"" + "x".repeat(512) + "\"}");
        return (delivery, prior) -> prior < times
                ? new Reaction.ResetMidBody(bytesBeforeReset, big)
                : Reaction.noContent();
    }

    /** Close cleanly without writing a response. */
    public static Behaviour closeWithoutResponseThenAccept(int times) {
        return (delivery, prior) -> prior < times
                ? new Reaction.CloseWithoutResponse()
                : Reaction.noContent();
    }

    /** Take a long time, then succeed. Probes the producer's read timeout. */
    public static Behaviour slowThenAccept(long delayMillis) {
        return (delivery, prior) -> new Reaction.RespondAfter(delayMillis, Reaction.ok());
    }

    /** Write bytes that are not a valid HTTP response. */
    public static Behaviour malformedThenAccept(int times) {
        byte[] garbage = "NOT-HTTP nonsense\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
        return (delivery, prior) -> prior < times
                ? new Reaction.Malformed(garbage)
                : Reaction.noContent();
    }

    /** Accept, but trickle the response so the connection stays busy. */
    public static Behaviour dripResponse(int chunkSize, long delayPerChunkMillis) {
        return (delivery, prior) -> new Reaction.DripBody(chunkSize, delayPerChunkMillis, Reaction.ok());
    }
}
