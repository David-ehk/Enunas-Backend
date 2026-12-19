package com.enunas.backend.payment;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MollieWebhookControllerTest extends AbstractDiscountIntegrationTest {

    /** Apple Pay can be paid before the id is attached: 404 makes Mollie retry instead of dropping it. */
    @Test
    @SuppressWarnings("rawtypes")
    void webhookForUnknownPaymentIdAnswers404SoMollieRetries() {
        var h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("id", "tr_unknown");
        ResponseEntity<Map> r = rest.exchange("/webhooks/mollie", HttpMethod.POST, new HttpEntity<>(form, h), Map.class);
        assertThat(r.getStatusCode().value()).isEqualTo(404);
    }
}
