package io.github.isinghayush007.hybridrag.health;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/health")
public class HealthController {

    private final DependencyReadiness readiness;

    public HealthController(DependencyReadiness readiness) {
        this.readiness = readiness;
    }

    @GetMapping("/live")
    public Mono<Map<String, String>> live() {
        return Mono.just(Map.of("status", "UP"));
    }

    @GetMapping("/ready")
    public Mono<ResponseEntity<ReadinessResult>> ready() {
        return readiness.check()
                .map(result -> ResponseEntity
                        .status(result.isUp() ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                        .body(result));
    }
}
