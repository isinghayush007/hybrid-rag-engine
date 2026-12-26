package io.github.isinghayush007.hybridrag.diagnostics;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class HttpClientConfiguration {

    @Bean
    RestClient.Builder restClientBuilder(DownstreamHttpInterceptor downstreamHttpInterceptor) {
        return RestClient.builder().requestInterceptor(downstreamHttpInterceptor);
    }
}
