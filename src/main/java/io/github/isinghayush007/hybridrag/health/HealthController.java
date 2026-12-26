package io.github.isinghayush007.hybridrag.health;

import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/health")
public class HealthController {

    @GetMapping("/live")
    public Mono<Map<String, String>> live() {
        return Mono.just(Map.of("status", "UP"));
    }

    @GetMapping("/ready")
    public Mono<Map<String, String>> ready() {
        return Mono.just(Map.of("status", "UP"));
    }
}