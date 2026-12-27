package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GoldenSetLoaderTest {

    private final GoldenSetLoader loader = new GoldenSetLoader();

    @Test
    void parsesValidJsonlIncludingNullableGoldAnswerAndBlankLines() {
        String jsonl = """
                {"question":"What is hybrid retrieval?","goldAnswer":"BM25 plus vectors.","goldChunkIds":["c1","c2"],"category":"factoid","answerable":true}

                {"question":"Is this documented?","goldAnswer":null,"goldChunkIds":[],"category":"unanswerable","answerable":false}
                """;

        List<GoldenExample> examples = loader.parse(jsonl);

        assertThat(examples).hasSize(2);
        assertThat(examples.getFirst().question()).isEqualTo("What is hybrid retrieval?");
        assertThat(examples.getFirst().goldAnswer()).isEqualTo("BM25 plus vectors.");
        assertThat(examples.getFirst().goldChunkIds()).containsExactly("c1", "c2");
        assertThat(examples.getFirst().category()).isEqualTo("factoid");
        assertThat(examples.getFirst().answerable()).isTrue();
        assertThat(examples.get(1).goldAnswer()).isNull();
        assertThat(examples.get(1).goldChunkIds()).isEmpty();
        assertThat(examples.get(1).answerable()).isFalse();
    }

    @Test
    void parsesCrlfAndStripsUtf8Bom() {
        String jsonl = "\uFEFF" + validLine("q1") + "\r\n" + validLine("q2") + "\r\n";

        List<GoldenExample> examples = loader.parse(jsonl);

        assertThat(examples).extracting(GoldenExample::question).containsExactly("q1", "q2");
    }

    @Test
    void returnedListIsImmutable() {
        List<GoldenExample> examples = loader.parse(validLine("q1"));

        assertThatThrownBy(() -> examples.add(new GoldenExample("q2", null, List.of(), "c", false)))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsMalformedJsonWithPhysicalLineNumber() {
        String jsonl = validLine("q1") + "\n" + validLine("q2") + "\n" + "{\"question\":";

        assertThatThrownBy(() -> loader.parse(jsonl))
                .isInstanceOfSatisfying(GoldenSetParseException.class, error -> {
                    assertThat(error.lineNumber()).isEqualTo(3);
                    assertThat(error).hasMessageContaining("line 3: invalid JSON");
                });
    }

    @Test
    void reportsPhysicalLineNumberWhenBlankLinesPrecedeMalformedRecord() {
        String jsonl = validLine("q1") + "\n\n" + validLine("q2") + "\n   \n" + "{\"question\":";

        assertThatThrownBy(() -> loader.parse(jsonl))
                .isInstanceOfSatisfying(GoldenSetParseException.class, error -> {
                    assertThat(error.lineNumber()).isEqualTo(5);
                    assertThat(error).hasMessageContaining("line 5: invalid JSON");
                });
    }

    @Test
    void rejectsNonObjectLine() {
        assertLineError("[]", 1, "expected a JSON object");
    }

    @Test
    void rejectsUnknownField() {
        String line = "{" + fields() + ",\"surprise\":1}";

        assertLineError(line, 1, "unknown field 'surprise'");
    }

    @Test
    void rejectsMissingRequiredFields() {
        assertLineError(
                "{\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":true}",
                1,
                "missing required field 'question'");
        assertLineError(
                "{\"question\":\"q\",\"category\":\"c\",\"answerable\":true}",
                1,
                "missing required field 'goldChunkIds'");
        assertLineError(
                "{\"question\":\"q\",\"goldChunkIds\":[],\"answerable\":true}",
                1,
                "missing required field 'category'");
        assertLineError(
                "{\"question\":\"q\",\"goldChunkIds\":[],\"category\":\"c\"}",
                1,
                "missing required field 'answerable'");
    }

    @Test
    void rejectsWrongFieldTypes() {
        assertLineError(
                "{\"question\":7,\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":true}",
                1,
                "field 'question' must be a string");
        assertLineError(
                "{\"question\":\"q\",\"goldChunkIds\":\"c1\",\"category\":\"c\",\"answerable\":true}",
                1,
                "field 'goldChunkIds' must be an array of strings");
        assertLineError(
                "{\"question\":\"q\",\"goldChunkIds\":[\"c1\",2],\"category\":\"c\",\"answerable\":true}",
                1,
                "field 'goldChunkIds[1]' must be a string");
        assertLineError(
                "{\"question\":\"q\",\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":\"yes\"}",
                1,
                "field 'answerable' must be a boolean");
        assertLineError(
                "{\"question\":\"q\",\"goldAnswer\":7,\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":true}",
                1,
                "field 'goldAnswer' must be a string or null");
    }

    @Test
    void rejectsBlankValuesAndDuplicateChunkIds() {
        assertLineError(
                "{\"question\":\"  \",\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":true}",
                1,
                "field 'question' must not be blank");
        assertLineError(
                "{\"question\":\"q\",\"goldAnswer\":\" \\n\",\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":true}",
                1,
                "field 'goldAnswer' must not be blank when provided");
        assertLineError(
                "{\"question\":\"q\",\"goldChunkIds\":[],\"category\":\"\",\"answerable\":true}",
                1,
                "field 'category' must not be blank");
        assertLineError(
                "{\"question\":\"q\",\"goldChunkIds\":[\"c1\",\"\"],\"category\":\"c\",\"answerable\":true}",
                1,
                "field 'goldChunkIds[1]' must not be blank");
        assertLineError(
                "{\"question\":\"q\",\"goldChunkIds\":[\"c1\",\"c1\"],\"category\":\"c\",\"answerable\":true}",
                1,
                "contains duplicate 'c1'");
    }

    @Test
    void rejectsDuplicateObjectKeys() {
        String line = "{\"question\":\"q\",\"question\":\"q2\",\"goldChunkIds\":[],"
                + "\"category\":\"c\",\"answerable\":true}";

        assertLineError(line, 1, "invalid JSON");
    }

    @Test
    void rejectsTrailingTokens() {
        assertLineError(validLine("q1") + " " + validLine("q2"), 1, "invalid JSON");
    }

    @Test
    void loadsFromFile(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("golden.jsonl");
        Files.writeString(file, validLine("q1") + "\n" + validLine("q2") + "\n", StandardCharsets.UTF_8);

        assertThat(loader.load(file)).extracting(GoldenExample::question).containsExactly("q1", "q2");
    }

    private static String validLine(String question) {
        return "{\"question\":\"" + question + "\",\"goldAnswer\":null,\"goldChunkIds\":[\"c1\"],"
                + "\"category\":\"factoid\",\"answerable\":true}";
    }

    private static String fields() {
        return "\"question\":\"q\",\"goldChunkIds\":[],\"category\":\"c\",\"answerable\":true";
    }

    private static void assertLineError(String jsonl, int lineNumber, String messagePart) {
        assertThatThrownBy(() -> new GoldenSetLoader().parse(jsonl))
                .isInstanceOfSatisfying(GoldenSetParseException.class, error -> {
                    assertThat(error.lineNumber()).isEqualTo(lineNumber);
                    assertThat(error).hasMessageContaining("line " + lineNumber + ":");
                    assertThat(error).hasMessageContaining(messagePart);
                });
    }
}