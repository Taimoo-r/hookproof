package io.hookproof.suite;

import io.hookproof.receiver.Behaviour;
import io.hookproof.receiver.FaultReceiver;
import io.hookproof.verify.SchemeDetector;

/**
 * What a check is handed: a receiver it can make misbehave, a producer it can provoke, and one
 * method that ties the two together.
 */
public final class ProbeContext {

    private final FaultReceiver receiver;
    private final ProducerDriver producer;
    private final SuiteConfig config;
    private final SchemeDetector detector;

    public ProbeContext(FaultReceiver receiver, ProducerDriver producer, SuiteConfig config) {
        this.receiver = receiver;
        this.producer = producer;
        this.config = config;
        SchemeDetector base = SchemeDetector.withDefaults();
        this.detector = config.customSignatureHeader() == null
                ? base
                : base.alsoTrying(config.customSignatureHeader());
    }

    public FaultReceiver receiver() {
        return receiver;
    }

    public ProducerDriver producer() {
        return producer;
    }

    public SuiteConfig config() {
        return config;
    }

    public SchemeDetector detector() {
        return detector;
    }

    /** Silence needed to confirm nothing more is coming once the expected count has arrived. */
    private static final long CONFIRM_QUIET_MILLIS = 1_500;

    /**
     * How much longer than its own largest gap a schedule must stay silent before it is considered
     * finished. A doubling schedule will not suddenly pause far longer than its previous step, so
     * two and a half times that step is a safe stopping rule without being slow.
     */
    private static final double GAP_MULTIPLIER = 2.5;

    /**
     * Runs an open ended scenario: one where the number of attempts is itself the thing being
     * measured, so only silence can end it.
     */
    public ProbeRun probe(Behaviour behaviour) throws Exception {
        return probe(behaviour, Integer.MAX_VALUE);
    }

    /**
     * Runs a scenario whose shape implies a specific number of attempts, for example
     * "reject three times then accept" implying four.
     *
     * <p>Passing the expectation is not just an optimisation. It lets the probe stop as soon as the
     * sequence has clearly completed, instead of waiting out a silence long enough to be safe for a
     * producer with a much slower schedule. The adaptive fallback still applies, so a producer that
     * gives up early is handled correctly rather than waiting for the cap.
     */
    public ProbeRun probe(Behaviour behaviour, int expectedAttempts) throws Exception {
        return probe(behaviour, expectedAttempts, config.quietPeriod().toMillis(), config.maxWait().toMillis());
    }

    /**
     * Runs a scenario that deliberately induces a delay of its own, raising the settle floor to
     * cover it.
     *
     * <p>The adaptive rule cannot help here. It widens the wait based on gaps already observed, and
     * a scenario that stalls the very first attempt has no gaps to learn from, so it would fall
     * back to the floor and stop before the delay it just asked for. A receiver that holds a
     * request for fourteen seconds, or answers 429 with {@code Retry-After: 6}, has to pass that
     * number in explicitly.
     *
     * @param minQuietMillis silence floor, which must exceed any delay this scenario itself causes
     */
    public ProbeRun probe(Behaviour behaviour, int expectedAttempts, long minQuietMillis, long maxWaitMillis)
            throws Exception {
        producer.reset();
        receiver.clear();
        receiver.behave(behaviour);

        long started = System.nanoTime();
        String subscription = producer.subscribe(receiver.url(), config.secret());
        String hint = producer.emit(subscription);

        var deliveries = receiver.awaitSettled(
                expectedAttempts,
                CONFIRM_QUIET_MILLIS,
                minQuietMillis,
                GAP_MULTIPLIER,
                maxWaitMillis);
        long elapsed = (System.nanoTime() - started) / 1_000_000L;

        return ProbeRun.from(subscription, hint, deliveries, elapsed);
    }
}
