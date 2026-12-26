package io.github.isinghayush007.hybridrag;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.isinghayush007.hybridrag.support.PostgresIntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HealthControllerTest extends PostgresIntegrationTestBase {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void reportsLivenessAndReadiness() {
        ResponseEntity<String> live = restTemplate.getForEntity("/health/live", String.class);
        ResponseEntity<String> ready = restTemplate.getForEntity("/health/ready", String.class);

        assertThat(live.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(live.getBody()).contains("\"status\":\"UP\"");
        assertThat(ready.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ready.getBody()).contains("\"status\":\"UP\"");
    }
}
