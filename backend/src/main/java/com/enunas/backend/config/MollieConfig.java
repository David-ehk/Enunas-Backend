package com.enunas.backend.config;

import java.time.Duration;
import com.mollie.mollie.utils.HTTPClient;
import com.mollie.mollie.utils.SpeakeasyHTTPClient;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import com.mollie.mollie.Client;
import com.mollie.mollie.models.components.Security;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MollieConfig {

    private final String apiKey;
    private final Duration timeout;

    public MollieConfig(@Value("${mollie.api.key}") String apiKey,
                        @Value("${mollie.timeout:20s}") Duration timeout) {
        this.apiKey = apiKey;
        this.timeout = timeout;
    }

    @Bean
    public Client mollieClient() {
        return builder().build();
    }

    /** Apart from {@link #mollieClient()} only so a test can point it at a local stub. */
    Client.Builder builder() {
        return Client.builder()
                .client(withTimeout(timeout))
                .security(Security.builder()
                        .apiKey(apiKey)
                        .build());
    }

    /**
     * The SDK sets no timeout, so a hanging call would hang the request thread for good.
     * ponytail: the JDK timeout runs until the response headers; a body that stalls after them is not covered.
     * The SDK's sync calls (the only ones we make) all go through {@code send}.
     */
    private static HTTPClient withTimeout(Duration timeout) {
        return new SpeakeasyHTTPClient() {
            @Override
            public HttpResponse<InputStream> send(HttpRequest request)
                    throws IOException, InterruptedException, URISyntaxException {
                return super.send(HttpRequest.newBuilder(request, (name, value) -> true).timeout(timeout).build());
            }
        };
    }

}
