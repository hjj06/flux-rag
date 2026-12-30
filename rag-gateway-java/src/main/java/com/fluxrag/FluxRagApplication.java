package com.fluxrag;

import com.fluxrag.config.FluxRagProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(FluxRagProperties.class)
public class FluxRagApplication {

    public static void main(String[] args) {
        SpringApplication.run(FluxRagApplication.class, args);
    }
}
