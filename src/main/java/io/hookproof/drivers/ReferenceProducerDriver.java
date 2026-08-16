package io.hookproof.drivers;

import io.hookproof.reference.Policy;
import io.hookproof.reference.ReferenceProducer;
import io.hookproof.suite.ProducerDriver;

/** Drives the in process reference engine. */
public final class ReferenceProducerDriver implements ProducerDriver {

    private final String name;
    private final String description;
    private final ReferenceProducer producer;

    public ReferenceProducerDriver(String name, String description, Policy policy) {
        this.name = name;
        this.description = description;
        this.producer = new ReferenceProducer(policy);
    }

    public static ReferenceProducerDriver sliceMimic() {
        return new ReferenceProducerDriver(
                "reference/slice-mimic",
                "in process engine modelling the proposal's described design "
                        + "(body only HMAC, 1/2/4/8s backoff, no jitter, Retry-After ignored). "
                        + "A model, not the real slice.",
                Policy.sliceMimic());
    }

    public static ReferenceProducerDriver recommended() {
        return new ReferenceProducerDriver(
                "reference/recommended",
                "the same engine with Standard Webhooks signing, 429 retried, Retry-After honoured and jitter on",
                Policy.recommended());
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String description() {
        return description;
    }

    @Override
    public String subscribe(String targetUrl, String secret) {
        return producer.subscribe(targetUrl, secret);
    }

    @Override
    public String emit(String subscriptionId) {
        return producer.emit(subscriptionId);
    }

    @Override
    public void reset() {
        producer.reset();
    }

    @Override
    public void close() {
        producer.close();
    }
}
