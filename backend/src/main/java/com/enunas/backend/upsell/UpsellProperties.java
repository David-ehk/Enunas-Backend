package com.enunas.backend.upsell;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("app.upsell")
public record UpsellProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("0.2") double probability,
        @DefaultValue("10") int percent,
        @DefaultValue("10") int windowMinutes) {
}
