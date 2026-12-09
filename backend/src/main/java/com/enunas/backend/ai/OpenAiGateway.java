package com.enunas.backend.ai;

import com.enunas.backend.exception.ErrorCode;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.RequestOptions;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseUsage;
import com.openai.models.responses.StructuredResponse;
import com.openai.models.responses.StructuredResponseCreateParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.InterruptedIOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

/**
 * The only place that talks to OpenAI: one client, a per-brand daily cap, structured output into a
 * Java class. Never logs what was sent or received, only brand, model, tokens and duration.
 */
@Slf4j
@Component
@EnableConfigurationProperties(OpenAiProperties.class)
public class OpenAiGateway {

    public enum Feature { SIZE_CHART_EXTRACTION, PRODUCT_SUGGESTION }

    private final OpenAiProperties properties;
    private final JdbcTemplate jdbc;
    private volatile OpenAIClient client;

    public OpenAiGateway(OpenAiProperties properties, JdbcTemplate jdbc) {
        this.properties = properties;
        this.jdbc = jdbc;
    }

    public <T> T ask(Long brandId, Feature feature, String instructions, ResponseInputItem.Message input,
                     Class<T> outputType) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            log.error("OPENAI_API_KEY is not set; AI feature {} is unavailable", feature);
            throw new AiException(HttpStatus.BAD_GATEWAY, "AI assistance is not available right now");
        }
        Settings settings = settingsFor(feature);
        claim(brandId, feature, settings.dailyLimit());

        String model = settings.model();
        Duration timeout = settings.timeout();
        long started = System.currentTimeMillis();
        try {
            StructuredResponseCreateParams<T> params = ResponseCreateParams.builder()
                    .model(model)
                    .instructions(instructions)
                    .inputOfResponse(List.of(ResponseInputItem.ofMessage(input)))
                    .store(false)
                    .text(outputType)
                    .build();
            StructuredResponse<T> response = client().responses()
                    .create(params, RequestOptions.builder().timeout(timeout).build());
            log.info("ai_call feature={} brandId={} model={} tokens={} ms={}", feature, brandId, model,
                    response.usage().map(ResponseUsage::totalTokens).orElse(0L), System.currentTimeMillis() - started);
            return response.output().stream()
                    .flatMap(item -> item.message().stream())
                    .flatMap(message -> message.content().stream())
                    .flatMap(content -> content.outputText().stream())
                    .findFirst()
                    .orElseThrow(() -> new AiException(HttpStatus.BAD_GATEWAY, "The AI returned no answer"));
        } catch (AiException e) {
            throw e;
        } catch (RuntimeException e) {
            boolean timedOut = causedByTimeout(e);
            // Class and status only: SDK messages can echo parts of the input or output.
            log.warn("ai_call_failed feature={} brandId={} model={} error={} status={} ms={}", feature, brandId, model,
                    e.getClass().getSimpleName(),
                    e instanceof OpenAIServiceException s ? s.statusCode() : "-", System.currentTimeMillis() - started);
            throw timedOut
                    ? new AiException(HttpStatus.GATEWAY_TIMEOUT, "The AI took too long to answer")
                    : new AiException(HttpStatus.BAD_GATEWAY, "The AI request failed");
        }
    }

    private record Settings(String model, Duration timeout, int dailyLimit) {}

    private Settings settingsFor(Feature feature) {
        return switch (feature) {
            case SIZE_CHART_EXTRACTION ->
                    new Settings(properties.model(), properties.timeout(), properties.dailyExtractionLimit());
            case PRODUCT_SUGGESTION ->
                    new Settings(properties.suggestModel(), properties.suggestTimeout(), properties.dailySuggestionLimit());
        };
    }

    /** One atomic statement, so parallel requests cannot slip past the limit. */
    private void claim(Long brandId, Feature feature, int limit) {
        int claimed = jdbc.update("""
                INSERT INTO ai_usage (brand_id, feature, used_on, uses) VALUES (?, ?, ?, 1)
                ON CONFLICT (brand_id, feature, used_on) DO UPDATE SET uses = ai_usage.uses + 1
                WHERE ai_usage.uses < ?
                """, brandId, feature.name(), LocalDate.now(), limit);
        if (claimed == 0) {
            throw new AiException(HttpStatus.TOO_MANY_REQUESTS,
                    "Daily AI limit of " + limit + " reached, try again tomorrow", ErrorCode.AI_DAILY_LIMIT);
        }
    }

    private OpenAIClient client() {
        OpenAIClient result = client;
        if (result == null) {
            synchronized (this) {
                if (client == null) {
                    client = OpenAIOkHttpClient.builder()
                            .apiKey(properties.apiKey())
                            .baseUrl(properties.baseUrl())
                            .maxRetries(0) // a retry would double the timeout and the bill
                            .build();
                }
                result = client;
            }
        }
        return result;
    }

    private static boolean causedByTimeout(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedIOException) return true;
        }
        return false;
    }
}
