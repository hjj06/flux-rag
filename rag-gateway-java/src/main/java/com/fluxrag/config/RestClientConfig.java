package com.fluxrag.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class RestClientConfig {

    @Bean
    public RestClient pythonEngineRestClient(FluxRagProperties props) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(props.pythonEngine().connectTimeoutMs());
        factory.setReadTimeout(props.pythonEngine().readTimeoutMs());
        return RestClient.builder()
                .baseUrl(props.pythonEngine().baseUrl())
                .requestFactory(factory)
                .build();
    }
}
