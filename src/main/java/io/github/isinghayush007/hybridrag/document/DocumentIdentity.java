package io.github.isinghayush007.hybridrag.document;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Stable document and version identifiers.
 *
 * <p>The formulas are shared by production registration and the evaluation harness so the same
 * source URI and content/version inputs always resolve to the same IDs.
 */
public final class DocumentIdentity {

    private DocumentIdentity() {
    }

    /** Deterministic ID used by both document and version formulas. */
    public static String stableId(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }

    public static String documentId(String sourceUri) {
        return stableId("document|" + sourceUri);
    }

    public static String versionId(String documentId, String contentSha256, String indexConfigHash) {
        return stableId(documentId + "|" + contentSha256 + "|" + indexConfigHash);
    }

    public static String documentIdForSourceUri(String sourceUri) {
        return documentId(sourceUri);
    }

    public static String versionIdFor(
            String documentId, String contentSha256, String indexConfigHash) {
        return versionId(documentId, contentSha256, indexConfigHash);
    }
}