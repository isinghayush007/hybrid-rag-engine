package io.github.isinghayush007.hybridrag.answer;

import io.github.isinghayush007.hybridrag.answer.AnswerModels.AskRequest;
import io.github.isinghayush007.hybridrag.answer.AnswerModels.AskResponse;
import io.github.isinghayush007.hybridrag.diagnostics.DiagnosticContext;
import io.github.isinghayush007.hybridrag.diagnostics.RequestDiagnosticsFilter;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@RestController
public class AskController {

    private final GroundedAnswerService answerService;

    public AskController(GroundedAnswerService answerService) {
        this.answerService = answerService;
    }

    @PostMapping("/v1/ask")
    public Mono<AskResponse> ask(@Valid @RequestBody AskRequest request, ServerWebExchange exchange) {
        return answerService.ask(request.question(), traceId(exchange));
    }

    private String traceId(ServerWebExchange exchange) {
        DiagnosticContext diagnostics = exchange.getAttribute(
                RequestDiagnosticsFilter.DIAGNOSTIC_CONTEXT_ATTRIBUTE);
        return diagnostics == null ? UUID.randomUUID().toString() : diagnostics.getTraceId();
    }
}