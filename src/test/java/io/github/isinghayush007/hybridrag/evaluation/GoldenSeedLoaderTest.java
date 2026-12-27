package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class GoldenSeedLoaderTest {

    private final GoldenSeedLoader loader = new GoldenSeedLoader();

    @Test
    void parsesFiveGoldenFieldsPlusEvidenceAnchors() {
        String jsonl = """
                {"question":"How do I configure it?","goldAnswer":"Set the property.","goldChunkIds":[],"category":"direct-factual","answerable":true,"evidenceAnchors":[{"sourceUri":"https://docs.example.test/guide","headingPath":["Guide","Configuration"],"page":3,"evidenceText":"Set the property.","expectedMatchCount":1}]}
                """;

        GoldenSeed seed = loader.parse(jsonl).getFirst();

        assertThat(seed.question()).isEqualTo("How do I configure it?");
        assertThat(seed.goldAnswer()).isEqualTo("Set the property.");
        assertThat(seed.goldChunkIds()).isEmpty();
        assertThat(seed.category()).isEqualTo("direct-factual");
        assertThat(seed.answerable()).isTrue();
        assertThat(seed.evidenceAnchors()).singleElement().satisfies(anchor -> {
            assertThat(anchor.sourceUri()).isEqualTo("https://docs.example.test/guide");
            assertThat(anchor.headingPath()).containsExactly("Guide", "Configuration");
            assertThat(anchor.page()).isEqualTo(3);
            assertThat(anchor.evidenceText()).isEqualTo("Set the property.");
            assertThat(anchor.expectedMatchCount()).isEqualTo(1);
        });
    }

    @Test
    void acceptsOptionalHeadingAndPageAndKeepsExistingGoldIds() {
        String jsonl = """
                {"question":"Q?","goldAnswer":null,"goldChunkIds":["c1"],"category":"unanswerable","answerable":false,"evidenceAnchors":[{"sourceUri":"https://example.test/p","evidenceText":"exact text","expectedMatchCount":2}]}
                """;

        GoldenSeed seed = loader.parse(jsonl).getFirst();

        assertThat(seed.goldChunkIds()).containsExactly("c1");
        assertThat(seed.evidenceAnchors().getFirst().headingPath()).isNull();
        assertThat(seed.evidenceAnchors().getFirst().page()).isNull();
        assertThat(seed.evidenceAnchors().getFirst().expectedMatchCount()).isEqualTo(2);
    }

    @Test
    void rejectsUnknownAnchorFields() {
        String jsonl = """
                {"question":"Q?","goldAnswer":null,"goldChunkIds":[],"category":"direct-factual","answerable":true,"evidenceAnchors":[{"sourceUri":"https://example.test/p","evidenceText":"text","expectedMatchCount":1,"surprise":1}]}
                """;
        assertThatThrownBy(() -> loader.parse(jsonl))
                .isInstanceOf(GoldenSetParseException.class)
                .hasMessageContaining("unknown field 'surprise'");
    }

    @Test
    void rejectsInvalidAnchors() {
        assertThatThrownBy(() -> loader.parse(anchorLine(
                "\"evidenceText\":\"text\",\"expectedMatchCount\":0")))
                .isInstanceOf(GoldenSetParseException.class)
                .hasMessageContaining("expectedMatchCount")
                .hasMessageContaining("positive");
        assertThatThrownBy(() -> loader.parse(anchorLine(
                "\"evidenceText\":\"  \",\"expectedMatchCount\":1")))
                .isInstanceOf(GoldenSetParseException.class)
                .hasMessageContaining("evidenceText");
        assertThatThrownBy(() -> loader.parse(anchorLine(
                "\"page\":0,\"evidenceText\":\"text\",\"expectedMatchCount\":1")))
                .isInstanceOf(GoldenSetParseException.class)
                .hasMessageContaining("page")
                .hasMessageContaining("positive");
        assertThatThrownBy(() -> loader.parse(anchorLine(
                "\"headingPath\":[\"\"],\"evidenceText\":\"text\",\"expectedMatchCount\":1")))
                .isInstanceOf(GoldenSetParseException.class)
                .hasMessageContaining("headingPath[0]");
    }

    @Test
    void rejectsMissingAnchorsAndUnknownSeedFields() {
        assertThatThrownBy(() -> loader.parse(
                "{\"question\":\"Q\",\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":true}"))
                .isInstanceOf(GoldenSetParseException.class)
                .hasMessageContaining("missing required field 'evidenceAnchors'");
        assertThatThrownBy(() -> loader.parse(
                "{\"question\":\"Q\",\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":true," +
                        "\"evidenceAnchors\":[],\"surprise\":1}"))
                .isInstanceOf(GoldenSetParseException.class)
                .hasMessageContaining("unknown field 'surprise'");
    }

    private static String anchorLine(String extraAnchorFields) {
        return """
                {"question":"Q?","goldAnswer":null,"goldChunkIds":[],"category":"direct-factual","answerable":true,"evidenceAnchors":[{"sourceUri":"https://example.test/p",%s}]}
                """.formatted(extraAnchorFields);
    }
}