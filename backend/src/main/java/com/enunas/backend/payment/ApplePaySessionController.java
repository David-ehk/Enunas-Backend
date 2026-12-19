package com.enunas.backend.payment;

import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRetryLaterException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/checkout/apple-pay")
@RequiredArgsConstructor
public class ApplePaySessionController {

    public record ApplePaySessionRequest(@NotBlank String validationUrl) {}

    private final PaymentProvider paymentProvider;

    @PostMapping("/session")
    public Map<String, Object> session(@Valid @RequestBody ApplePaySessionRequest request) {
        requireAppleHost(request.validationUrl());
        try {
            return paymentProvider.requestApplePaySession(request.validationUrl());
        } catch (PaymentRetryLaterException e) {
            throw e; // its handler already answers with a fixed text
        } catch (PaymentException e) {
            log.error("Apple Pay session request failed: {}", e.getMessage());
            throw new PaymentException("Apple Pay is currently unavailable. Please choose another payment method.", e);
        }
    }

    /** SSRF guard: Mollie must only be pointed at Apple's own https hosts. */
    private static void requireAppleHost(String url) {
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            if ("https".equals(uri.getScheme()) && host != null
                    && (host.equals("apple.com") || host.endsWith(".apple.com"))) {
                return;
            }
        } catch (URISyntaxException ignored) {
            // falls through to the rejection below
        }
        throw new IllegalArgumentException("validationUrl must be an https apple.com URL");
    }
}
