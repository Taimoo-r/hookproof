package io.hookproof.suite;

import io.hookproof.receiver.Delivery;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Everything observed during one scenario: the requests that arrived and the gaps between them. */
public record ProbeRun(
        String subscriptionId,
        String correlationHint,
        List<Delivery> deliveries,
        List<Long> gapsMillis,
        long wallClockMillis) {

    public static ProbeRun from(String subscriptionId, String hint, List<Delivery> deliveries, long wallClockMillis) {
        List<Long> gaps = new ArrayList<>();
        for (int i = 1; i < deliveries.size(); i++) {
            long nanos = deliveries.get(i).receivedAtNanos() - deliveries.get(i - 1).receivedAtNanos();
            gaps.add(nanos / 1_000_000L);
        }
        return new ProbeRun(subscriptionId, hint, List.copyOf(deliveries), List.copyOf(gaps), wallClockMillis);
    }

    public int attempts() {
        return deliveries.size();
    }

    public Optional<Delivery> first() {
        return deliveries.isEmpty() ? Optional.empty() : Optional.of(deliveries.get(0));
    }

    public Optional<Delivery> last() {
        return deliveries.isEmpty() ? Optional.empty() : Optional.of(deliveries.get(deliveries.size() - 1));
    }

    public boolean deliveredAtLeastOnce() {
        return !deliveries.isEmpty();
    }

    /** Gaps rendered for a report line, for example {@code 1.0s, 2.0s, 4.1s}. */
    public String gapSummary() {
        if (gapsMillis.isEmpty()) {
            return "no retries";
        }
        List<String> parts = new ArrayList<>();
        for (long gap : gapsMillis) {
            parts.add("%.1fs".formatted(gap / 1000.0));
        }
        return String.join(", ", parts);
    }
}
