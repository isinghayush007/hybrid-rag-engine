package io.github.isinghayush007.hybridrag.evaluation;

import io.github.isinghayush007.hybridrag.answer.AnswerExecution;
import io.github.isinghayush007.hybridrag.answer.AnswerModels;
import io.github.isinghayush007.hybridrag.answer.ClaudeProperties;
import io.github.isinghayush007.hybridrag.answer.GroundedAnswerService;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Runs one golden question through the production answer path and the offline judge.
 *
 * <p>Answer latency/tokens/cost are measured separately from judge latency/tokens/cost: the
 * judge is an evaluation-time operation, not part of the serving path. Judge failures are
 * propagated as operational errors rather than converted into zero scores.
 */
@Component
public final class EvaluationAnswerPathEvaluator {

    private final GroundedAnswerService answerService;
    private final EvaluationJudgeClient judgeClient;
    private final EvaluationCostCalculator costCalculator;
    private final String pinnedAnswerModel;
    private final String pinnedJudgeModel;

    @Autowired
    public EvaluationAnswerPathEvaluator(
            GroundedAnswerService answerService,
            EvaluationJudgeClient judgeClient,
            EvaluationCostCalculator costCalculator,
            ClaudeProperties claudeProperties) {
        this(
                answerService,
                judgeClient,
                costCalculator,
                claudeProperties == null ? null : claudeProperties.model(),
                judgeClient == null ? null : judgeClient.model());
    }

    public EvaluationAnswerPathEvaluator(
            GroundedAnswerService answerService,
            EvaluationJudgeClient judgeClient,
            EvaluationCostCalculator costCalculator) {
        this(answerService, judgeClient, costCalculator, null, null);
    }

    public EvaluationAnswerPathEvaluator(
            GroundedAnswerService answerService,
            EvaluationJudgeClient judgeClient,
            EvaluationCostCalculator costCalculator,
            String pinnedAnswerModel,
            String pinnedJudgeModel) {
        if (answerService == null || judgeClient == null || costCalculator == null) {
            throw new IllegalArgumentException("answerService, judgeClient and costCalculator are required");
        }
        this.answerService = answerService;
        this.judgeClient = judgeClient;
        this.costCalculator = costCalculator;
        this.pinnedAnswerModel = blankToNull(pinnedAnswerModel);
        this.pinnedJudgeModel = blankToNull(pinnedJudgeModel);
    }

    public EvaluationAnswerPathEvaluator(
            GroundedAnswerService answerService,
            EvaluationJudgeClient judgeClient,
            Map<String, ModelPrice> modelPrices,
            double cohereUsdPerQuery) {
        this(answerService, judgeClient,
                new EvaluationCostCalculator(modelPrices, cohereUsdPerQuery));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public Mono<AnswerPathEvaluation> evaluate(GoldenExample example, String traceId) {
        if (example == null) {
            return Mono.error(new IllegalArgumentException("example must not be null"));
        }
        return evaluate(example.question(), example.goldAnswer(), traceId);
    }

    public Mono<AnswerPathEvaluation> evaluate(
            String question, String goldAnswer, String traceId) {
        return Mono.defer(() -> {
            long startedAt = System.nanoTime();
            return answerService.askForEvaluation(question, traceId)
                    .flatMap(execution -> evaluateExecution(
                            question, goldAnswer, execution, elapsedMillis(startedAt)));
        });
    }

    private Mono<AnswerPathEvaluation> evaluateExecution(
            String question,
            String goldAnswer,
            AnswerExecution execution,
            long answerLatencyMs) {
        double answerCost = costCalculator.answerCost(
                pinnedAnswerModel == null ? execution.answerModel() : pinnedAnswerModel,
                execution.inputTokens(),
                execution.outputTokens(),
                execution.rerankCalls());
        if (!AnswerModels.ANSWERED.equals(execution.response().status())) {
            return Mono.just(new AnswerPathEvaluation(
                    execution, null, answerLatencyMs, 0, answerCost, 0.0));
        }
        return Mono.defer(() -> {
            long judgeStartedAt = System.nanoTime();
            return judgeClient
                    .judge(
                            question,
                            goldAnswer,
                            execution.response().answer(),
                            execution.contextPassages())
                    .map(assessment -> new AnswerPathEvaluation(
                            execution,
                            assessment,
                            answerLatencyMs,
                            elapsedMillis(judgeStartedAt),
                            answerCost,
                            costCalculator.judgeCost(
                                    pinnedJudgeModel == null
                                            ? assessment.model()
                                            : pinnedJudgeModel,
                                    assessment.inputTokens(),
                                    assessment.outputTokens())));
        });
    }

    private static long elapsedMillis(long startedAtNanos) {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos));
    }
}