package io.hookproof.suite;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.hookproof.receiver.Delivery;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads CloudEvents attributes out of a delivery in either HTTP transport mode.
 *
 * <p>Binary mode puts the attributes in {@code ce-*} headers and leaves the body as the raw event
 * data. Structured mode puts everything in a JSON body under
 * {@code application/cloudevents+json}. Both are valid, and a suite that only understood one would
 * report a perfectly compliant producer as sending no CloudEvent at all.
 */
public final class CloudEventView {

    /** The attributes CloudEvents 1.0 marks REQUIRED. */
    public static final List<String> REQUIRED_ATTRIBUTES = List.of("specversion", "id", "source", "type");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public enum Mode {
        BINARY, STRUCTURED, NOT_A_CLOUDEVENT
    }

    private final Mode mode;
    private final Map<String, String> attributes;
    private final String parseError;

    private CloudEventView(Mode mode, Map<String, String> attributes, String parseError) {
        this.mode = mode;
        this.attributes = attributes;
        this.parseError = parseError;
    }

    public static CloudEventView of(Delivery delivery) {
        String contentType = delivery.header("Content-Type").orElse("").toLowerCase(java.util.Locale.ROOT);

        if (delivery.headers().has("ce-specversion")) {
            Map<String, String> attributes = new LinkedHashMap<>();
            delivery.headers().asMap().forEach((name, values) -> {
                if (name.startsWith("ce-") && !values.isEmpty()) {
                    attributes.put(name.substring(3), values.get(0));
                }
            });
            return new CloudEventView(Mode.BINARY, attributes, null);
        }

        if (contentType.contains("cloudevents+json") || contentType.contains("application/json")) {
            try {
                JsonNode root = MAPPER.readTree(delivery.body());
                if (root != null && root.has("specversion")) {
                    Map<String, String> attributes = new LinkedHashMap<>();
                    root.fieldNames().forEachRemaining(field -> {
                        JsonNode value = root.get(field);
                        attributes.put(field, value.isValueNode() ? value.asText() : value.toString());
                    });
                    return new CloudEventView(Mode.STRUCTURED, attributes, null);
                }
                return new CloudEventView(Mode.NOT_A_CLOUDEVENT, Map.of(), "JSON body has no specversion field");
            } catch (Exception e) {
                return new CloudEventView(Mode.NOT_A_CLOUDEVENT, Map.of(), "body is not valid JSON: " + e.getMessage());
            }
        }

        return new CloudEventView(Mode.NOT_A_CLOUDEVENT, Map.of(),
                "content type %s is neither cloudevents+json nor application/json".formatted(
                        contentType.isEmpty() ? "(absent)" : contentType));
    }

    public Mode mode() {
        return mode;
    }

    public boolean isCloudEvent() {
        return mode != Mode.NOT_A_CLOUDEVENT;
    }

    public Optional<String> attribute(String name) {
        return Optional.ofNullable(attributes.get(name));
    }

    public Optional<String> eventId() {
        return attribute("id");
    }

    public Map<String, String> attributes() {
        return Map.copyOf(attributes);
    }

    public List<String> missingRequiredAttributes() {
        return REQUIRED_ATTRIBUTES.stream().filter(a -> !attributes.containsKey(a)).toList();
    }

    public Optional<String> parseError() {
        return Optional.ofNullable(parseError);
    }
}
