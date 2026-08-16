package io.hookproof.receiver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Case insensitive, order preserving, multi valued HTTP headers.
 *
 * <p>Case insensitivity is not a nicety here. Producers disagree about casing, and a check that
 * looked for {@code Webhook-Id} would silently report "no signature" against a producer that sent
 * {@code webhook-id}. That failure mode looks exactly like a real finding, which makes it the worst
 * kind of bug for a tool whose whole job is reporting findings.
 */
public final class Headers {

    private final Map<String, List<String>> byLowerName = new LinkedHashMap<>();
    private final Map<String, String> originalCase = new LinkedHashMap<>();

    public void add(String name, String value) {
        String key = name.toLowerCase(Locale.ROOT);
        byLowerName.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
        originalCase.putIfAbsent(key, name);
    }

    /** First value for the header, or empty if absent. */
    public Optional<String> first(String name) {
        List<String> values = byLowerName.get(name.toLowerCase(Locale.ROOT));
        return values == null || values.isEmpty() ? Optional.empty() : Optional.of(values.get(0));
    }

    public List<String> all(String name) {
        return byLowerName.getOrDefault(name.toLowerCase(Locale.ROOT), List.of());
    }

    public boolean has(String name) {
        return byLowerName.containsKey(name.toLowerCase(Locale.ROOT));
    }

    /** Header names as the sender actually cased them. */
    public List<String> names() {
        return List.copyOf(originalCase.values());
    }

    public Map<String, List<String>> asMap() {
        return Collections.unmodifiableMap(byLowerName);
    }

    /** Names that look like a signature header, used to detect an unknown signing scheme. */
    public List<String> signatureLikeNames() {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : originalCase.entrySet()) {
            String lower = e.getKey();
            if (lower.contains("signature") || lower.contains("hmac") || lower.endsWith("-sig")) {
                out.add(e.getValue());
            }
        }
        return out;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        byLowerName.forEach((k, v) -> sb.append(originalCase.get(k)).append(": ").append(String.join(", ", v)).append('\n'));
        return sb.toString();
    }
}
