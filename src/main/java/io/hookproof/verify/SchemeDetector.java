package io.hookproof.verify;

import io.hookproof.receiver.Delivery;

import java.util.List;
import java.util.Optional;

/**
 * Works out which signing scheme a producer is using from the headers it sends.
 *
 * <p>Detection is by header shape, which is reliable because the schemes deliberately use
 * distinctive names. Where nothing matches, the detector still reports any header that looks
 * signature shaped so the operator can point the suite at it explicitly rather than being told
 * there is no signature at all.
 */
public final class SchemeDetector {

    private final List<SignatureScheme> known;

    public SchemeDetector(List<SignatureScheme> known) {
        this.known = List.copyOf(known);
    }

    public static SchemeDetector withDefaults() {
        return new SchemeDetector(List.of(
                new StandardWebhooksScheme(),
                new StripeScheme(),
                new GitHubScheme(),
                RawBodyHmacScheme.apicurio()));
    }

    /** Adds a bespoke header name to the front of the detection order. */
    public SchemeDetector alsoTrying(String customHeaderName) {
        var extended = new java.util.ArrayList<SignatureScheme>();
        extended.add(new RawBodyHmacScheme(customHeaderName));
        extended.addAll(known);
        return new SchemeDetector(extended);
    }

    public Optional<SignatureScheme> detect(Delivery delivery) {
        return known.stream().filter(scheme -> scheme.detect(delivery)).findFirst();
    }

    /** Signature shaped headers that no known scheme claimed. */
    public List<String> unclaimedSignatureHeaders(Delivery delivery) {
        if (detect(delivery).isPresent()) {
            return List.of();
        }
        return delivery.headers().signatureLikeNames();
    }
}
