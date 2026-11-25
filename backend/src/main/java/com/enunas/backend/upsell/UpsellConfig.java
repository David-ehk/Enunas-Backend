package com.enunas.backend.upsell;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.security.SecureRandom;
import java.util.function.DoubleSupplier;

@Configuration
@EnableConfigurationProperties(UpsellProperties.class)
class UpsellConfig {

    /** The eligibility roll, [0, 1). A bean so tests can fix the outcome. */
    @Bean
    DoubleSupplier upsellRandom() {
        return new SecureRandom()::nextDouble;
    }
}
