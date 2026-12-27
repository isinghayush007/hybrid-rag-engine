package io.github.isinghayush007.hybridrag.health;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

public record ReadinessResult(String status, Map<String, ComponentHealth> components) {

    @JsonIgnore
    public boolean isUp() {
        return "UP".equals(status);
    }

    public record ComponentHealth(
            String status,
            @JsonInclude(JsonInclude.Include.NON_NULL) String detail) {

        static ComponentHealth up() {
            return new ComponentHealth("UP", null);
        }

        static ComponentHealth down(String detail) {
            return new ComponentHealth("DOWN", detail);
        }
    }
}