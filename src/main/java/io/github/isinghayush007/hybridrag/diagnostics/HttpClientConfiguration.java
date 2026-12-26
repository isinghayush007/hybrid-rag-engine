package io.github.isinghayush007.hybridrag.diagnostics;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class HttpClientConfiguration {

    @Bean
    WebClient.Builder webClientBuilder(DownstreamHttpExchangeFilter exchangeFilter) {
        return WebClient.builder().filter(exchangeFilter);
    }
}