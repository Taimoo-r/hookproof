package io.hookproof.suite;

/**
 * Adapter for whatever delivery engine is under test.
 *
 * <p>The suite only needs three things from a producer: register a subscription, cause exactly one
 * event, and forget everything. Keeping the contract this narrow is what lets the same checks run
 * against an in process reference engine, a running Apicurio Registry, and anything else that
 * speaks HTTP webhooks.
 */
public interface ProducerDriver extends AutoCloseable {

    /** Short identifier used in report filenames and tables. */
    String name();

    /** One line describing exactly what was under test, including version or branch. */
    String description();

    /**
     * Registers a subscription delivering to {@code targetUrl}, signed with {@code secret}.
     *
     * @return an opaque subscription id to pass back to {@link #emit}
     */
    String subscribe(String targetUrl, String secret) throws Exception;

    /**
     * Causes exactly one event to be queued for the given subscription.
     *
     * @return a correlation hint that may appear in the payload, or null if the producer offers none
     */
    String emit(String subscriptionId) throws Exception;

    /** Removes every subscription and abandons anything still queued. */
    void reset() throws Exception;

    @Override
    default void close() throws Exception {
        // most drivers have nothing to release
    }
}
