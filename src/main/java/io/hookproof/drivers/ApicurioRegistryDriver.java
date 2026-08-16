package io.hookproof.drivers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.hookproof.suite.ProducerDriver;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Drives a running Apicurio Registry with the webhook slice deployed.
 *
 * <p>Subscriptions are created through the admin webhook resource, and an event is provoked by
 * creating an artifact, which is the cheapest storage write that produces one.
 *
 * <p>This adapter encodes assumptions about a REST surface that is not upstream yet: the
 * subscription endpoint path and its JSON field names. They follow the shape described in the
 * proposal. If the merged API differs, the two constants and {@link #subscriptionPayload} are the
 * only things that need editing, and the checks themselves are unaffected.
 */
public final class ApicurioRegistryDriver implements ProducerDriver {

    private static final String WEBHOOKS_PATH = "/apis/registry/v3/admin/webhooks";
    private static final String GROUPS_PATH = "/apis/registry/v3/groups";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String baseUrl;
    private final String groupId;
    private final HttpClient http;
    private final List<String> createdSubscriptions = new ArrayList<>();
    private final List<String> createdArtifacts = new ArrayList<>();

    public ApicurioRegistryDriver(String baseUrl, String groupId) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.groupId = groupId;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public String name() {
        return "apicurio-registry";
    }

    @Override
    public String description() {
        return "Apicurio Registry at " + baseUrl + ", group " + groupId;
    }

    @Override
    public String subscribe(String targetUrl, String secret) throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(baseUrl + WEBHOOKS_PATH))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(subscriptionPayload(targetUrl, secret)))
                .build());

        if (response.statusCode() >= 300) {
            throw new IllegalStateException(
                    "could not create a subscription, %d: %s".formatted(response.statusCode(), response.body()));
        }

        JsonNode body = MAPPER.readTree(response.body());
        String id = firstText(body, "id", "subscriptionId", "webhookId")
                .orElseThrow(() -> new IllegalStateException(
                        "subscription created but no id field found in: " + response.body()));
        createdSubscriptions.add(id);
        return id;
    }

    private static String subscriptionPayload(String targetUrl, String secret) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("endpoint", targetUrl);
        payload.put("secret", secret);
        payload.put("enabled", true);
        payload.putArray("eventTypes"); // empty means every type
        return payload.toString();
    }

    @Override
    public String emit(String subscriptionId) throws Exception {
        String artifactId = "hookproof-" + UUID.randomUUID();

        // Shape verified against CreateArtifact in the upstream v3 openapi.json.
        ObjectNode content = MAPPER.createObjectNode();
        content.put("content", "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"type\":\"object\"}");
        content.put("contentType", "application/json");

        ObjectNode firstVersion = MAPPER.createObjectNode();
        firstVersion.set("content", content);

        ObjectNode create = MAPPER.createObjectNode();
        create.put("artifactId", artifactId);
        create.put("artifactType", "JSON");
        create.set("firstVersion", firstVersion);

        String url = "%s%s/%s/artifacts".formatted(baseUrl, GROUPS_PATH, encode(groupId));
        HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(create.toString(), StandardCharsets.UTF_8))
                .build());

        if (response.statusCode() >= 300) {
            throw new IllegalStateException(
                    "could not create an artifact, %d: %s".formatted(response.statusCode(), response.body()));
        }
        createdArtifacts.add(artifactId);
        return artifactId;
    }

    @Override
    public void reset() throws Exception {
        for (String id : createdSubscriptions) {
            trySend(HttpRequest.newBuilder(URI.create(baseUrl + WEBHOOKS_PATH + "/" + encode(id)))
                    .DELETE()
                    .build());
        }
        createdSubscriptions.clear();

        for (String artifactId : createdArtifacts) {
            String url = "%s%s/%s/artifacts/%s".formatted(baseUrl, GROUPS_PATH, encode(groupId), encode(artifactId));
            trySend(HttpRequest.newBuilder(URI.create(url)).DELETE().build());
        }
        createdArtifacts.clear();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void trySend(HttpRequest request) {
        try {
            http.send(request, HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            // Cleanup is best effort. A registry that will not delete a probe artifact is not a
            // reason to abandon the run, and leftovers are named so they are easy to spot.
        }
    }

    private static java.util.Optional<String> firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && value.isTextual()) {
                return java.util.Optional.of(value.asText());
            }
        }
        return java.util.Optional.empty();
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
