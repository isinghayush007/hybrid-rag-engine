package io.github.isinghayush007.hybridrag.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.isinghayush007.hybridrag.answer.ClaudeAnswerClient;
import io.github.isinghayush007.hybridrag.answer.GeneratedAnswer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.core.io.ClassPathResource;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class EvaluationJudgeClientTest {

    private static final String QUESTION = "How long is a reset link valid?";
    private static final String GOLD = "Reset links expire after 20 minutes.";
    private static final String ANSWER = "Reset links expire after 20 minutes [chunk-1].";
    private static final List<String> CONTEXT = List.of(
            "Passage 1\nchunk_id: chunk-1\ntext:\nReset links expire after 20 minutes.");

    private final ClaudeAnswerClient answerClient = Mockito.mock(ClaudeAnswerClient.class);
    private final EvaluationJudgeClient client = new EvaluationJudgeClient(
            answerClient,
            new EvaluationJudgeProperties(
                    "judge-model", 321, "evaluation/judge-prompt-v1.txt"));

    @Test
    void pinsModelPromptAndTokenBudgetAndParsesStrictJson() throws Exception {
        when(answerClient.generate(eq("judge-model"), eq(321), anyString(), anyString()))
                .thenReturn(Mono.just(new GeneratedAnswer(
                        "{\"correctness\":0.9,\"faithfulness\":0.8,"
                                + "\"rationale\":\"Supported.\"}",
                        "judge-model-actual",
                        11,
                        7)));

        StepVerifier.create(client.judge(QUESTION, GOLD, ANSWER, CONTEXT))
                .assertNext(assessment -> {
                    assertThat(assessment.correctness()).isEqualTo(0.9);
                    assertThat(assessment.faithfulness()).isEqualTo(0.8);
                    assertThat(assessment.rationale()).isEqualTo("Supported.");
                    assertThat(assessment.model()).isEqualTo("judge-model-actual");
                    assertThat(assessment.inputTokens()).isEqualTo(11);
                    assertThat(assessment.outputTokens()).isEqualTo(7);
                    assertThat(assessment.promptSha256()).isEqualTo(resourceSha256());
                })
                .verifyComplete();

        ArgumentCaptor<String> systemPrompt = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userPrompt = ArgumentCaptor.forClass(String.class);
        verify(answerClient).generate(
                eq("judge-model"), eq(321), systemPrompt.capture(), userPrompt.capture());
        assertThat(systemPrompt.getValue()).isEqualTo(resourceText());
        assertThat(userPrompt.getValue())
                .contains(QUESTION)
                .contains(GOLD)
                .contains(ANSWER)
                .contains("Passage 1\nchunk_id: chunk-1");
        assertThat(client.promptSha256()).hasSize(64);
        assertThat(client.model()).isEqualTo("judge-model");
        assertThat(client.maxTokens()).isEqualTo(321);
        assertThat(client.promptResource())
                .isEqualTo("evaluation/judge-prompt-v1.txt");
    }

    @Test
    void judgeConfigurationMergesNestedPropertiesWithFlatOverrides() {
        EvaluationJudgeProperties nested = new EvaluationJudgeProperties(
                "nested-model", 321, "evaluation/judge-prompt-v1.txt");
        EvaluationProperties defaults = new EvaluationProperties(
                false, "./corpus", "./golden.jsonl", "./output", 1, 20, 10,
                "./baseline-lucene", "baseline-collection", false, false);
        assertThat(EvaluationJudgeClient.merge(nested, defaults)).isEqualTo(nested);

        EvaluationProperties flatOverrides = EvaluationTestFixtures.properties(
                true,
                "bm25",
                false,
                false,
                java.nio.file.Path.of("/tmp/output"),
                java.nio.file.Path.of("/tmp/corpus.json"),
                java.nio.file.Path.of("/tmp/corpus"),
                java.util.Map.of());
        EvaluationJudgeProperties merged =
                EvaluationJudgeClient.merge(nested, flatOverrides);
        assertThat(merged.model()).isEqualTo("judge-model");
        assertThat(merged.maxTokens()).isEqualTo(321);
        assertThat(merged.promptResource()).isEqualTo("evaluation/judge-prompt-v1.txt");
    }

    @Test
    void validZeroScoresAreNotTreatedAsFailures() {
        when(answerClient.generate(eq("judge-model"), eq(321), anyString(), anyString()))
                .thenReturn(Mono.just(new GeneratedAnswer(
                        "{\"correctness\":0.0,\"faithfulness\":0.0,"
                                + "\"rationale\":\"Unsupported.\"}",
                        "judge-model",
                        1,
                        1)));

        StepVerifier.create(client.judge(QUESTION, GOLD, ANSWER, CONTEXT))
                .assertNext(assessment -> {
                    assertThat(assessment.correctness()).isZero();
                    assertThat(assessment.faithfulness()).isZero();
                })
                .verifyComplete();
    }

    @Test
    void malformedJudgeOutputFailsOperationally() {
        List<String> malformed = List.of(
                "not json",
                "```json\n{\"correctness\":1.0,\"faithfulness\":1.0,"
                        + "\"rationale\":\"ok\"}\n```",
                "{\"correctness\":1.0,\"faithfulness\":1.0}",
                "{\"correctness\":\"high\",\"faithfulness\":1.0,\"rationale\":\"ok\"}",
                "{\"correctness\":1.5,\"faithfulness\":1.0,\"rationale\":\"ok\"}",
                "{\"correctness\":1.0,\"faithfulness\":1.0,\"rationale\":\"ok\"} trailing");
        for (String output : malformed) {
            when(answerClient.generate(eq("judge-model"), eq(321), anyString(), anyString()))
                    .thenReturn(Mono.just(new GeneratedAnswer(
                            output, "judge-model", 1, 1)));

            StepVerifier.create(client.judge(QUESTION, GOLD, ANSWER, CONTEXT))
                    .expectError(EvaluationJudgeException.class)
                    .verify();
        }
    }

    @Test
    void missingPromptResourceFailsAtStartup() {
        EvaluationJudgeProperties properties =
                new EvaluationJudgeProperties("judge-model", 100, "evaluation/does-not-exist.txt");

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new EvaluationJudgeClient(answerClient, properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("evaluation/does-not-exist.txt");
    }

    private static String resourceText() {
        try (var input = new ClassPathResource(
                "evaluation/judge-prompt-v1.txt").getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String resourceSha256() {
        try {
            byte[] bytes = resourceText().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}