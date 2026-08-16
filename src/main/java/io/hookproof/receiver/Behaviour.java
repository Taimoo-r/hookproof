package io.hookproof.receiver;

/**
 * Decides what the receiver does with each request.
 *
 * @see Scenarios for the catalogue of behaviours the conformance suite drives
 */
@FunctionalInterface
public interface Behaviour {

    /**
     * @param delivery           the request that just arrived
     * @param priorDeliveryCount how many requests arrived before this one, so a behaviour can say
     *                           "reject the first four and accept the fifth" without keeping state
     */
    Reaction reactTo(Delivery delivery, int priorDeliveryCount);
}
