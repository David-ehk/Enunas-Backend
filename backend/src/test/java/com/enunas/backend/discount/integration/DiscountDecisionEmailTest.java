package com.enunas.backend.discount.integration;

import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** The brand gets one mail when Enunas approves or rejects its discount code, and none for anything else. */
@SuppressWarnings("rawtypes")
class DiscountDecisionEmailTest extends AbstractDiscountIntegrationTest {

    @MockitoBean private EmailService emailService;

    private BrandFixture acme;
    private String brand;
    private String admin;
    private long code;

    @BeforeEach
    void seed() {
        acme = seedBrand("Acme", "acme", "0.3000");
        seedAdmin();
        brand = login("acme@it.local", "Brand123!");
        admin = login("admin@it.local", "Admin123!");
        code = ((Number) createWaitingBrandDiscount(brand, Map.of("code", "ACME10", "percent", 0.10))
                .getBody().get("id")).longValue();
    }

    @Test
    void approve_sendsOneMail_toTheLoginAddressWithoutAContactEmail() {
        assertThat(decide("approve", Map.of("version", 0)).getStatusCode().value()).isEqualTo(200);

        verify(emailService).sendHtmlEmail(eq("acme@it.local"), eq("Dein Rabattcode ACME10 ist freigegeben"),
                contains("Dein Code ACME10 funktioniert ab jetzt im Checkout"));
        verifyNoMoreInteractions(emailService);
    }

    @Test
    void approve_mailGoesToTheContactEmail() {
        jdbc.update("UPDATE brand_partners SET contact_email = 'team@acme.local' WHERE id = ?", acme.brand().getId());

        decide("approve", Map.of("version", 0));

        verify(emailService).sendHtmlEmail(eq("team@acme.local"), any(), any());
        verifyNoMoreInteractions(emailService);
    }

    @Test
    void reject_mailContainsTheReason() {
        assertThat(decide("reject", Map.of("version", 0, "reason", "Max. 10 % & nicht mehr"))
                .getStatusCode().value()).isEqualTo(200);

        verify(emailService).sendHtmlEmail(eq("acme@it.local"), eq("Dein Rabattcode ACME10 wurde nicht freigegeben"),
                contains("Grund: Max. 10 % &amp; nicht mehr"));
        verifyNoMoreInteractions(emailService);
    }

    @Test
    void refusedApproval_sendsNothing() {
        assertThat(decide("approve", Map.of("version", 99)).getStatusCode().value()).isEqualTo(409);

        verifyNoInteractions(emailService);
    }

    /** The mails would be untrue: the code does not work, and the brand cannot change it, while it is suspended. */
    @ParameterizedTest
    @ValueSource(strings = {"approve", "reject"})
    void decisionWhileTheBrandIsSuspended_isRefused_andSendsNothing(String decision) {
        jdbc.update("UPDATE brand_partners SET status = 'SUSPENDED' WHERE id = ?", acme.brand().getId());

        ResponseEntity<Map> resp = decide(decision, decision.equals("approve")
                ? Map.of("version", 0) : Map.of("version", 0, "reason", "Zu viel"));

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(409);
        assertThat(resp.getBody().get("message"))
                .isEqualTo("Die Marke ist gesperrt. Gib zuerst die Marke wieder frei, dann entscheide über den Code.");
        assertThat(jdbc.queryForObject("SELECT approval_status FROM discount_codes WHERE id = ?", String.class, code))
                .isEqualTo("WAITING");
        verifyNoInteractions(emailService);
    }

    @Test
    void block_sendsNothing() {
        assertThat(decide("block", null).getStatusCode().value()).isEqualTo(200);

        verifyNoInteractions(emailService);
    }

    @Test
    void brandEdit_sendsNothing() {
        assertThat(rest.exchange("/brand/discounts/" + code, HttpMethod.PUT,
                new HttpEntity<>(Map.of("percent", 0.05), auth(brand)), Map.class).getStatusCode().value()).isEqualTo(200);

        verifyNoInteractions(emailService);
    }

    @Test
    void approve_succeedsWhenTheMailFails() {
        doThrow(new RuntimeException("smtp down")).when(emailService).sendHtmlEmail(any(), any(), any());

        ResponseEntity<Map> resp = decide("approve", Map.of("version", 0));

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT approval_status FROM discount_codes WHERE id = ?", String.class, code))
                .isEqualTo("APPROVED");
        verify(emailService).sendHtmlEmail(any(), any(), any());
    }

    private ResponseEntity<Map> decide(String decision, Map<String, Object> body) {
        return rest.exchange("/admin/discounts/" + code + "/" + decision, HttpMethod.POST,
                new HttpEntity<>(body, auth(admin)), Map.class);
    }
}
