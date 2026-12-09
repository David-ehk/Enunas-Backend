package com.enunas.backend.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Binds {@code app.openai.*}; the values live in application.yaml. */
@ConfigurationProperties("app.openai")
public record OpenAiProperties(String apiKey, String model, String suggestModel, String baseUrl,
                               Duration timeout, Duration suggestTimeout,
                               int dailyExtractionLimit, int dailySuggestionLimit) {
}
