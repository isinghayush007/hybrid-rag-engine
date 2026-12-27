package io.github.isinghayush007.hybridrag.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DocumentIdentityTest {

    @Test
    void preservesLegacyDocumentAndVersionFormulas() {
        String sourceUri = "test://guide";
        String contentSha256 = Hashing.sha256("content");
        String indexConfigHash = "config-hash";
        String expectedDocumentId = stableId("document|" + sourceUri);
        String expectedVersionId = stableId(expectedDocumentId + "|" + contentSha256 + "|" + indexConfigHash);

        assertThat(DocumentIdentity.documentId(sourceUri)).isEqualTo(expectedDocumentId);
        assertThat(DocumentIdentity.documentIdForSourceUri(sourceUri)).isEqualTo(expectedDocumentId);
        assertThat(DocumentIdentity.versionId(expectedDocumentId, contentSha256, indexConfigHash))
                .isEqualTo(expectedVersionId);
        assertThat(DocumentIdentity.versionIdFor(expectedDocumentId, contentSha256, indexConfigHash))
                .isEqualTo(expectedVersionId);
    }

    private static String stableId(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
    }
}