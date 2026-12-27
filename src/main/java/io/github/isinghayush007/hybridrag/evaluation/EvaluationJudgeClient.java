package io.github.isinghayush007.hybridrag.evaluation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.isinghayush007.hybridrag.answer.ClaudeAnswerClient;
import io.github.isinghayush007.hybridrag.answer.GeneratedAnswer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Offline answer-quality judge with an independently pinned model, token budget, and prompt.
 *
 * <p>The prompt is a versioned classpath resource. Its SHA-256 is computed once at startup and
 * returned with every assessment so a run can record exactly which judge prompt produced it.
 * Only a strict JSON object with numeric {@code correctness}/{@code faithfulness} in [0,1] and a
 * textual {@code rationale} is accepted; anything else fails the judge operation.
 */
@Component
public class EvaluationJudgeClient {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final ClaudeAnswerClient answerClient;
    private final EvaluationJudgeProperties properties;
    private final String prompt;
    private final String promptSha256;

    @Autowired
    public EvaluationJudgeClient(
            ClaudeAnswerClient answerClient,
            EvaluationJudgeProperties judgeProperties,
            EvaluationProperties evaluationProperties) {
        this(answerClient, merge(judgeProperties, evaluationProperties));
    }

    /**
     * Merges the two supported configuration surfaces. The existing
     * {@code rag.evaluation.judge.*} bean supplies defaults; non-default flat
     * {@code rag.evaluation.judge-model}/{@code judge-max-tokens}/{@code judge-prompt-resource}
     * values override it. This keeps both surfaces consistent instead of silently bypassing one.
     */
    static EvaluationJudgeProperties merge(
            EvaluationJudgeProperties judgeProperties,
            EvaluationProperties evaluationProperties) {
        if (evaluationProperties == null) {
            return judgeProperties;
        }
        if (judgeProperties == null) {
            return new EvaluationJudgeProperties(
                    evaluationProperties.judgeModel(),
                    evaluationProperties.judgeMaxTokens(),
                    evaluationProperties.judgePromptResource());
        }
        String model = EvaluationProperties.DEFAULT_JUDGE_MODEL.equals(
                evaluationProperties.judgeModel())
                ? judgeProperties.model()
                : evaluationProperties.judgeModel();
        int maxTokens = evaluationProperties.judgeMaxTokens()
                == EvaluationProperties.DEFAULT_JUDGE_MAX_TOKENS
                ? judgeProperties.maxTokens()
                : evaluationProperties.judgeMaxTokens();
        String promptResource = EvaluationProperties.DEFAULT_JUDGE_PROMPT.equals(
                evaluationProperties.judgePromptResource())
                ? judgeProperties.promptResource()
                : evaluationProperties.judgePromptResource();
        return new EvaluationJudgeProperties(model, maxTokens, promptResource);
    }

    /** Direct construction with an explicit judge configuration (used by tests). */
    public EvaluationJudgeClient(
            ClaudeAnswerClient answerClient, EvaluationJudgeProperties properties) {
        this.answerClient = answerClient;
        this.properties = properties;
        byte[] promptBytes = readPrompt(properties.promptResource());
        this.prompt = new String(promptBytes, StandardCharsets.UTF_8);
        this.promptSha256 = sha256(promptBytes);
    }

    public Mono<JudgeAssessment> judge(
            String question, String goldAnswer, String answer, List<String> contextPassages) {
        if (question == null || question.isBlank()) {
            return Mono.error(new IllegalArgumentException("Judge question must not be blank"));
        }
        if (answer == null || answer.isBlank()) {
            return Mono.error(new IllegalArgumentException("Judge answer must not be blank"));
        }
        String userPrompt = userPrompt(question, goldAnswer, answer, contextPassages);
        return answerClient
                .generate(properties.model(), properties.maxTokens(), prompt, userPrompt)
                .map(this::parse);
    }

    public String promptSha256() {
        return promptSha256;
    }

    public String promptResource() {
        return properties.promptResource();
    }

    public String model() {
        return properties.model();
    }

    public int maxTokens() {
        return properties.maxTokens();
    }

    private JudgeAssessment parse(GeneratedAnswer generated) {
        JsonNode root;
        try {
            root = MAPPER.readTree(generated.text());
        } catch (JsonProcessingException | RuntimeException error) {
            throw new EvaluationJudgeException("Judge returned malformed JSON", error);
        }
        if (root == null || !root.isObject() || root.size() != 3
                || !root.has("correctness") || !root.has("faithfulness") || !root.has("rationale")) {
            throw new EvaluationJudgeException(
                    "Judge response must contain exactly correctness, faithfulness, and rationale");
        }
        JsonNode correctness = root.get("correctness");
        JsonNode faithfulness = root.get("faithfulness");
        JsonNode rationale = root.get("rationale");
        if (!correctness.isNumber() || !faithfulness.isNumber() || !rationale.isTextual()) {
            throw new EvaluationJudgeException(
                    "Judge scores must be numeric and rationale must be textual");
        }
        return new JudgeAssessment(
                score(correctness.doubleValue(), "correctness"),
                score(faithfulness.doubleValue(), "faithfulness"),
                rationale.textValue(),
                generated.model(),
                generated.inputTokens(),
                generated.outputTokens(),
                promptSha256);
    }

    private static double score(double value, String field) {
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            throw new EvaluationJudgeException("Judge " + field + " must be between 0 and 1");
        }
        return value;
    }

    private static String userPrompt(
            String question, String goldAnswer, String answer, List<String> contextPassages) {
        String reference = goldAnswer == null || goldAnswer.isBlank()
                ? "(none supplied)"
                : goldAnswer;
        List<String> passages = contextPassages == null ? List.of() : contextPassages;
        String context = passages.isEmpty() ? "(none)" : String.join("\n\n", passages);
        return "Question:\n" + question
                + "\n\nReference answer:\n" + reference
                + "\n\nCandidate answer:\n" + answer
                + "\n\nContext passages:\n" + context;
    }

    private static byte[] readPrompt(String resourcePath) {
        try (InputStream input = new ClassPathResource(resourcePath).getInputStream()) {
            byte[] bytes = input.readAllBytes();
            if (bytes.length == 0) {
                throw new IllegalStateException("Judge prompt resource is empty: " + resourcePath);
            }
            return bytes;
        } catch (IOException error) {
            throw new IllegalStateException(
                    "Could not read judge prompt resource: " + resourcePath, error);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is not available", error);
        }
    }
}